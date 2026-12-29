package org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.ScheduledDeparturePlan;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationPresenceTracker;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopEvent;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopObserver;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/**
 * 按表运行的运行时门面：把已发布的时刻表翻译成"这辆车此刻该几点开"，以及"这辆车还能不能再接一班"。
 *
 * <p>它同时是 {@link ScheduledDeparturePlan} 的唯一实现、发车侧取"到点该发哪趟车"的来源，
 * 以及车辆交路边界的执行者，三者共用同一份缓存与同一套时刻换算，避免出现"发车按 A 算、扣车按 B 算"这种最难查的不一致。
 *
 * <p>三条安全约束贯穿全类：
 *
 * <ul>
 *   <li><b>不确定就返回空</b>。没绑定、没发布、缓存为空、时刻算不出来——一律回到自由运行， 而不是猜一个时间。空的代价是"这趟车没按表跑"，猜错的代价是"这趟车被扣在站里"。
 *   <li><b>不落库</b>。查询路径只读内存快照；快照由 {@link #reload(StorageProvider)} 在独立 tick 上刷新。
 *   <li><b>不写状态到调度层</b>。绑定只活在本类的 map 里，调度层拿到的永远只是一个时间或一个布尔。
 * </ul>
 *
 * <h2>车辆交路边界如何被执行</h2>
 *
 * <p>{@link #allowsLayoverReuse} 是"每辆车最终都会回库"在运行期的执行点。它的语义刻意很窄： 只回答"这辆车的 duty
 * 还有没有余额"，不负责把车送回库。完整链路是
 *
 * <pre>
 *   duty 跑完最后一班 → 复用被否决 → 列车留在 layover 闲置
 *                    → ReclaimManager 在 maxIdleSeconds 内派出 RETURN 票 → 回库
 * </pre>
 *
 * 回收动作仍然由既有的 {@code ReclaimManager} / {@code StorageSpawnManager} 完成——本类不复制一套车辆所有权，
 * 只是把"不准再接班"这个事实告诉它们。因此终止性有两道保险：计划本身的 duty 是有限的， 运行期的否决又保证了有限性不会被"恰好还有下一班"绕过。
 *
 * <p>按表发车时，回库不只靠闲置回收：每个 duty 在 {@link VehicleDuty#returnSecondOfDay()} 发出一张 RETURN 票 （{@link
 * #dueLegs}），而 {@link #allowsReturn} 保证这张票只带走交路已经跑完的车，不会把正等着跑下一班的车抓回车库。
 */
public final class TimetableService implements ScheduledDeparturePlan {

  /** 匹配车次时允许回看/前看的服务日，用于覆盖跨零点的班次。 */
  private static final List<Integer> SERVICE_DATE_OFFSETS = List.of(-1, 0, 1);

  private final Supplier<Instant> clock;
  private final Consumer<String> debugLogger;

  private volatile Settings settings = Settings.disabled();
  private volatile Snapshot snapshot = Snapshot.empty();

  /** 已发布表的计划站台：车次 → 停靠序号 → 股道节点。与 {@link #snapshot} 同在 {@link #reload} 里换。 */
  private volatile Map<UUID, Map<Integer, String>> platformPlans = Map.of();

  /** 计划站台的内容版本：只在计划表内容真的变化时递增，供 GTFS 之类的外部缓存判断要不要重建。 */
  private final AtomicLong platformPlansVersion = new AtomicLong();

  /** 车次绑定与 trip 占用。 */
  private final TripMatcher matcher;

  /** 交路进度、交路归属与三道闸。 */
  private final DutyLedger ledger;

  /** 解编生出的子交路由解下的那列车跑。 */
  private final SplitVehicles splitVehicles;

  /** 车次取消登记：站牌与公开事件读这里。 */
  private final TripCancellations cancellations = new TripCancellations();

  private final SkippedStops skippedStops = new SkippedStops();

  /** 各车在当前车次上已停完的最后一站；车半途离开时据此判断哪些站不再停。 */
  private final ConcurrentMap<String, ServedStops> servedStops = new ConcurrentHashMap<>();

  /** 各车在当前车次上逐站的到发偏差：晚点追赶读最近一次，跑完一趟结账成一行日志。 */
  private final TripDelayLedger delays = new TripDelayLedger();

  /** 运维告警（同线路多张表同时发布等），关调试日志也要看得见。 */
  private volatile Consumer<String> warningLogger = message -> {};

  private volatile Consumer<TripCancellations.Cancellation> cancellationListener =
      cancellation -> {};

  private volatile Runnable stopSkipListener = () -> {};

  /** 出票侧还有没有某个交路意图的票在等车；由时刻表出票时由出票层装上。默认恒否。 */
  private volatile Predicate<TicketIntent> pendingTicket = intent -> false;

  /** 列车名 → 车型（出车编组标签归一后的键）：区分车型的交路只让同车型的车接。 */
  private volatile Function<String, Optional<String>> consistOfTrain = name -> Optional.empty();

  /** 不按表跑的列车（叫来的车）：不匹配车次、不绑交路、不按表扣车。 */
  private volatile java.util.function.Predicate<String> unscheduledTrain = name -> false;

  /** 交路 → 首站是不是 CRET（在这条交路上从车库出车）：已发布档案不记运营线路的出库点，要查交路本身。默认都不是。 */
  private volatile Function<UUID, Optional<Boolean>> cretLookup = routeId -> Optional.of(false);

  private Instant nextOwnerCheck = Instant.MIN;

  private TimetableDutyStore dutyStore;

  /** 已发布表由异步任务重载，恢复请求必须对主线程出票可见。 */
  private volatile boolean dutyRecoveryPending;

  /** 每辆旧车只候选紧接着的一班。出票前复核归属与进度，不回扫全日线路，也不补发出库首班。 */
  private final ConcurrentMap<TicketIntent, RecoveredDeparture> recoveredDepartures =
      new ConcurrentHashMap<>();

  /** 同一交路号可能已换表或换车，不能沿用旧车的续班或回库。 */
  private record RecoveredDeparture(String train, long tableVersion, UUID lastTrip) {}

  /** 开服或重载表后补登缺车交路只做一次：每轮都补会把提前跑完、被回收的交路反复当成缺车，重复派车。 */
  private volatile boolean unboundRecoveryPending = true;

  private boolean restoringDuties;

  /** 读交路记录失败已经告警过：恢复每次出票都会重试，持续失败只告警一次，恢复成功后复位。 */
  private boolean dutyRecoveryWarned;

  /** 一次匹配里交路进度与归属先后都会变，合并成一次写回；期间的变化记在 {@link #persistDeferredDirty}。只在主线程读写。 */
  private boolean persistDeferred;

  private boolean persistDeferredDirty;

  public TimetableService(Supplier<Instant> clock, Consumer<String> debugLogger) {
    this.clock = clock == null ? Instant::now : clock;
    this.debugLogger = debugLogger == null ? message -> {} : debugLogger;
    this.matcher = new TripMatcher(this.debugLogger);
    this.ledger = new DutyLedger(this.debugLogger);
    this.splitVehicles = new SplitVehicles(this.debugLogger);
    ledger.setChangeListener(this::onDutyChanged);
  }

  /** 设置随列车保存的交路记录。 */
  public void setDutyStore(TimetableDutyStore store) {
    dutyStore = store;
    dutyRecoveryPending = store != null;
    ledger.resetMissedStarts();
    unboundRecoveryPending = true;
  }

  /**
   * 恢复当前已发布表中的车辆归属和进度，必须在补车前执行。
   *
   * <p>读记录或恢复出错时不抛出：保持待恢复（期间 {@link #recoverUnboundDuties} 不补车），下次出票再试。
   * 同一交路有两辆车带着记录时按车名取第一辆，结果与读出的顺序无关。
   */
  public void restoreDutyBindings(Instant now) {
    if (!settings.enabled() || !dutyRecoveryPending || now == null) {
      return;
    }
    restoringDuties = true;
    try {
      List<Map.Entry<String, String>> saved = new ArrayList<>(dutyStore.read().entrySet());
      saved.sort(
          Comparator.comparing(
                  (Map.Entry<String, String> entry) -> String.valueOf(keyOf(entry.getKey())))
              .thenComparing(Map.Entry::getKey));
      for (Map.Entry<String, String> entry : saved) {
        DutyRecoveryToken.parse(entry.getValue())
            .ifPresent(token -> restoreDuty(entry.getKey(), token, now));
      }
      dutyRecoveryPending = false;
      dutyRecoveryWarned = false;
    } catch (RuntimeException ex) {
      if (!dutyRecoveryWarned) {
        dutyRecoveryWarned = true;
        warningLogger.accept("恢复列车的交路归属失败，暂不补缺车交路，下次出票时重试：" + ex);
      }
      debugLogger.accept("TIMETABLE_DUTY_RESTORE_FAILED error=" + ex);
    } finally {
      restoringDuties = false;
    }
  }

  private void restoreDuty(String name, DutyRecoveryToken token, Instant now) {
    String key = keyOf(name);
    Timetable table = snapshot.byId().get(token.key().timetableId());
    if (key == null
        || table == null
        || unscheduled(name)
        || table.updatedAt().toEpochMilli() != token.tableVersion()
        || ledger.bindingOf(key).isPresent()
        || ledger.heldByOther(token.key(), key)) {
      return;
    }
    LocalDate today = LocalDate.ofInstant(now, table.zoneId());
    Optional<VehicleDuty> duty = table.duty(token.key().dutyId());
    if (duty.isPresent() && !now.isBefore(dutyRecoveryDeadline(table, duty.get(), token.key()))) {
      // 交路早已回库（停服过夜最常见）：绑回去只会被判严重晚点、退役并取消那一天的班次；清掉记录，这辆车按没有交路的车处理。
      debugLogger.accept(
          "TIMETABLE_DUTY_RESTORE_EXPIRED train=" + name + " duty=" + token.key().describe());
      dutyStore.write(name, Optional.empty());
      return;
    }
    if (!SERVICE_DATE_OFFSETS.stream()
            .anyMatch(offset -> today.plusDays(offset).equals(token.key().serviceDate()))
        || duty.isEmpty()
        || token.assignedTrips() > duty.get().tripCount()
        || duty.get()
            .consist()
            .filter(
                consist ->
                    !org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistKey.same(
                        Optional.of(consist), consistOfTrain.apply(name)))
            .isPresent()) {
      return;
    }
    Optional<TimetableTrip> trip =
        token
            .lastTrip()
            .flatMap(table::trip)
            .filter(last -> last.dutyId().filter(duty.get().id()::equals).isPresent());
    if (token.lastTrip().isPresent() && trip.isEmpty()) {
      return;
    }
    ledger.bind(name, key, token.key(), "persistent-restore");
    if (trip.isPresent()) {
      Instant departure = table.departureOnServiceDay(trip.get(), token.key().serviceDate());
      matcher.assignExact(
          key, name, table, trip.get(), LocalDate.ofInstant(departure, table.zoneId()), departure);
      ledger.restoreProgress(key, duty.get(), token.assignedTrips(), trip.get().id());
    } else if (!duty.get().tripIds().isEmpty()) {
      ledger.restoreProgress(
          key,
          duty.get(),
          token.assignedTrips(),
          duty.get().tripIds().get(Math.min(token.assignedTrips(), duty.get().tripCount() - 1)));
    }
    if (!settings.spawnEnabled() || token.assignedTrips() == 0) {
      return;
    }
    // 普通车的上次车次必须和进度吻合。替补走行没有展示车次，以要接的班次占位。
    var ids = duty.get().tripIds();
    int next = token.assignedTrips();
    boolean returning = next == ids.size();
    if (trip.isPresent() && !trip.get().id().equals(ids.get(next - 1))
        || returning && (trip.isEmpty() || duty.get().returnRouteId().isEmpty())
        || !returning && !DutyCoupling.NONE.equals(duty.get().coupling())) {
      return;
    }
    TicketIntent intent =
        new TicketIntent(
            table.id(),
            duty.get().id(),
            token.key().serviceDate(),
            returning ? RouteOperationType.RETURN : RouteOperationType.OPERATION,
            returning ? 0 : next);
    ledger
        .progressOf(key)
        .ifPresent(
            progress ->
                recoveredDepartures.put(
                    intent,
                    new RecoveredDeparture(key, token.tableVersion(), progress.lastTripId())));
  }

  /** 只取原车能接的下一班运营票。原票若也在追补窗口内，由出票层按同一交路意图去重。 */
  public List<DueTrip> drainRecoveredContinuations(Instant now, Predicate<UUID> serviceReady) {
    return drainRecovered(RouteOperationType.OPERATION, now, serviceReady);
  }

  /** 首轮出票取回停服期间错过的带客回库。实体归属、末班进度和服务日必须仍相符。 */
  public List<DueLeg> drainRecoveredReturns(Instant now, Predicate<UUID> serviceReady) {
    var trips = drainRecovered(RouteOperationType.RETURN, now, serviceReady);
    if (trips.isEmpty()) {
      return List.of();
    }
    List<DueLeg> recovered = new ArrayList<>(trips.size());
    for (var due : trips) {
      var table = due.timetable();
      due.trip()
          .dutyId()
          .flatMap(table::duty)
          .ifPresent(
              duty ->
                  recovered.add(
                      new DueLeg(
                          table,
                          duty,
                          RouteOperationType.RETURN,
                          due.trip().routeId(),
                          table.serviceDayOf(due.trip(), due.serviceDate()),
                          due.departure())));
    }
    recovered.sort(Comparator.comparing(DueLeg::departure).thenComparing(DueLeg::code));
    return List.copyOf(recovered);
  }

  /** 车底可能比出车计划先恢复。只有服务暂缺时保留候选，未来任务和已过窗口的任务交回正常时钟。 */
  private List<DueTrip> drainRecovered(
      RouteOperationType kind, Instant now, Predicate<UUID> serviceReady) {
    if (now == null || dutyRecoveryPending || recoveredDepartures.isEmpty()) {
      return List.of();
    }
    Settings current = settings;
    List<DueTrip> recovered = new ArrayList<>();
    recoveredDepartures.forEach(
        (intent, saved) -> {
          if (intent.kind() != kind) {
            return;
          }
          var due = recoveredDeparture(intent, saved, now, current);
          if (due.isPresent() && !serviceReady.test(due.get().trip().routeId())) {
            return;
          }
          if (recoveredDepartures.remove(intent, saved)) {
            due.ifPresent(recovered::add);
          }
        });
    recovered.sort(
        Comparator.comparing(DueTrip::departure).thenComparing(due -> due.trip().tripCode()));
    return List.copyOf(recovered);
  }

  /** 恢复只补原车的接班机会，不能借此跨班、开新车或重放已经执行的回库。 */
  private Optional<DueTrip> recoveredDeparture(
      TicketIntent intent, RecoveredDeparture saved, Instant now, Settings current) {
    if (!current.enabled()
        || !current.spawnEnabled()
        || ledger
            .progressOf(saved.train())
            .filter(p -> saved.lastTrip().equals(p.lastTripId()))
            .isEmpty()) {
      return Optional.empty();
    }
    return readyDepartureFor(intent, saved.train())
        .filter(due -> due.timetable().updatedAt().toEpochMilli() == saved.tableVersion())
        .filter(this::notCancelled)
        .filter(due -> !matcher.claimed(due.timetable().id(), due.trip().id(), due.serviceDate()))
        .filter(
            due ->
                !due.departure().isAfter(now)
                    && due.departure().plus(current.assignTolerance()).isAfter(now)
                    && due.departure().plus(current.maxCatchUp()).isAfter(now))
        .filter(
            due ->
                intent.kind() == RouteOperationType.RETURN
                    || canRecoverContinuation(due, now, current));
  }

  /** 续班须在晚点上限内，并且能确认只从站内复用车底。外线、独立出库和未知 CRET 都不追补。 */
  private boolean canRecoverContinuation(DueTrip due, Instant now, Settings current) {
    if (!current.maxDelay().isZero() && !due.departure().plus(current.maxDelay()).isAfter(now)) {
      return false;
    }
    return due.timetable()
        .tripPlan(due.trip())
        .filter(
            plan ->
                plan.kind() == RouteOperationType.OPERATION
                    && !plan.external()
                    && !startsAtDepot(plan))
        .isPresent();
  }

  /** 交路恢复的截止时刻：服务日零点 + 计划回到车库的时刻 + 晚点上限（未设上限时不留余量）。 */
  private Instant dutyRecoveryDeadline(Timetable table, VehicleDuty duty, DutyKey key) {
    return key.serviceDate()
        .atStartOfDay(table.zoneId())
        .toInstant()
        .plusSeconds(duty.plannedEndSecondOfDay())
        .plus(settings.maxDelay());
  }

  private void onDutyChanged(String key) {
    if (persistDeferred) {
      persistDeferredDirty = true;
      return;
    }
    persistDuty(key);
  }

  /** 把一串账本变化合并成一次写回：变过才写，写的是最后的状态。 */
  private void changeDuty(String key, Runnable change) {
    if (persistDeferred) {
      change.run();
      return;
    }
    persistDeferred = true;
    persistDeferredDirty = false;
    try {
      change.run();
    } finally {
      persistDeferred = false;
    }
    if (persistDeferredDirty) {
      persistDeferredDirty = false;
      persistDuty(key);
    }
  }

  /** 交路变化时保存身份与位置；退役/解绑要清标记，不能在重启后再次抢回原交路。 */
  private void persistDuty(String key) {
    if (dutyStore == null || restoringDuties) {
      return;
    }
    Optional<String> token =
        ledger
            .bindingOf(key)
            .flatMap(
                bound ->
                    Optional.ofNullable(snapshot.byId().get(bound.timetableId()))
                        .map(
                            table -> {
                              Optional<DutyProgress> progress =
                                  ledger
                                      .progressOf(key)
                                      .filter(current -> current.dutyId().equals(bound.dutyId()));
                              return new DutyRecoveryToken(
                                      bound,
                                      table.updatedAt().toEpochMilli(),
                                      progress.map(DutyProgress::assignedTrips).orElse(0),
                                      matcher.get(key).map(TimetableAssignment::tripId))
                                  .encode();
                            }));
    dutyStore.write(ledger.displayName(key), token);
  }

  /** 更新配置；关闭时会立刻清空绑定，避免留下"已经不生效但还显示着"的状态。 */
  public void applySettings(Settings next) {
    Settings resolved = next == null ? Settings.disabled() : next;
    this.settings = resolved;
    if (!resolved.enabled()) {
      clearAssignments("settings-disabled");
      cancellations.clear();
      skippedStops.clear();
    }
  }

  /** 设置运维告警输出（插件日志的 WARNING）；传 {@code null} 不输出。 */
  public void setWarningLogger(Consumer<String> logger) {
    this.warningLogger = logger == null ? message -> {} : logger;
  }

  /**
   * 设置车次取消的监听者（公开事件桥）；传 {@code null} 取消监听。
   *
   * <p>回调发生在调度路径里（销毁列车、票据作废、出票轮询），监听者只能入队，不能做耗时操作。
   */
  public void setCancellationListener(Consumer<TripCancellations.Cancellation> listener) {
    this.cancellationListener = listener == null ? cancellation -> {} : listener;
  }

  /** 设置越站的监听者（站台屏据此立即刷新取消行）；传 {@code null} 取消监听。回调发生在主线程的车站处理里，只能做轻量操作。 */
  public void setStopSkipListener(Runnable listener) {
    this.stopSkipListener = listener == null ? () -> {} : listener;
  }

  /**
   * 列车在当前车次的这一站越站（驾驶员停过头太多，本站不停）：这趟车的这一站在站台屏上显示为取消，其余各站照常。
   *
   * @param trainName 列车
   * @param stopSequence 停靠序号（与交路进度下标同一口径）
   * @return 是否记下（列车没有绑定车次、找不到车次时为 false）
   */
  public boolean skipStop(String trainName, int stopSequence) {
    String key = keyOf(trainName);
    TimetableAssignment assignment = key == null ? null : matcher.get(key).orElse(null);
    if (assignment == null || stopSequence < 0) {
      return false;
    }
    Optional<Timetable> timetable = resolveTimetable(assignment);
    Optional<TimetableTrip> trip =
        timetable.flatMap(table -> table.tripByCode(assignment.tripCode()));
    if (timetable.isEmpty() || trip.isEmpty()) {
      return false;
    }
    boolean added =
        skippedStops.record(
            timetable.get().id(), trip.get().id(), assignment.serviceDate(), stopSequence);
    if (added) {
      debugLogger.accept(
          "TIMETABLE_STOP_SKIPPED train="
              + trainName
              + " trip="
              + assignment.tripCode()
              + " seq="
              + stopSequence);
      stopSkipListener.run();
    }
    return true;
  }

  /** 这趟车的这一站是否越站。 */
  public boolean stopSkipped(
      UUID timetableId, UUID tripId, LocalDate serviceDate, int stopSequence) {
    return skippedStops.contains(timetableId, tripId, serviceDate, stopSequence);
  }

  /**
   * 某趟车某一天越站的全部停靠序号（只读）。
   *
   * <p>GTFS-Realtime 的 {@code TripUpdate} 要按车次实例逐站标 {@code SKIPPED}。逐站查询会在 web 线程上按站数乘哈希扫一遍；
   * 这里一次取回不可变副本，语义与 {@link #stopSkipped} 相同。
   *
   * @param timetableId 时刻表
   * @param tripId 车次 UUID
   * @param serviceDate 起点发车所在日期
   * @return 停靠序号；没有越站时为空集
   */
  public Set<Integer> skippedStops(UUID timetableId, UUID tripId, LocalDate serviceDate) {
    if (timetableId == null || tripId == null || serviceDate == null) {
      return Set.of();
    }
    return skippedStops.sequences(timetableId, tripId, serviceDate);
  }

  /**
   * 装上"这张票还在等车"的探针。
   *
   * <p>续班票等着本交路的车时不按时刻作废（{@link #awaitsOwnVehicle}），所以"过了容差"不再等于"接不上"：回库闸要问出票侧这张票还在不在。
   *
   * @param probe 给交路意图，返回出票侧是否还有这张票在等车；{@code null} 恢复为恒否
   */
  public void setPendingTicketProbe(Predicate<TicketIntent> probe) {
    this.pendingTicket = probe == null ? intent -> false : probe;
  }

  /**
   * 查询某趟车的取消。
   *
   * @param timetableId 时刻表
   * @param tripId 车次
   * @param serviceDate 起点发车所在日期
   * @return 没有取消时为空
   */
  public Optional<TripCancellations.Cancellation> cancellationOf(
      UUID timetableId, UUID tripId, LocalDate serviceDate) {
    return cancellations.find(timetableId, tripId, serviceDate);
  }

  /**
   * 计划始发时刻落在 {@code [from, to)} 内的取消（见 {@link TripCancellations#between}）。
   *
   * @param from 起点（含）
   * @param to 终点（不含）
   */
  public List<TripCancellations.Cancellation> cancellationsBetween(Instant from, Instant to) {
    return cancellations.between(from, to);
  }

  /** 当前配置。 */
  public Settings settings() {
    return settings;
  }

  /**
   * 从存储重新加载已发布的时刻表。
   *
   * <p>加载失败时保留旧快照：一次数据库抖动不应该让全网列车同时脱表。
   *
   * <p>同一线路时段重叠的几张已发布表只有最近发布的生效（{@link PublishedTimetables}），其余告警并忽略。
   *
   * @param provider 存储提供者
   * @return 加载到的时刻表数量；失败时返回 -1
   */
  public int reload(StorageProvider provider) {
    if (provider == null) {
      return -1;
    }
    try {
      PublishedTimetables.Selection selection =
          PublishedTimetables.select(provider.timetables().listPublished());
      for (PublishedTimetables.Shadowed shadowed : selection.shadowed()) {
        warningLogger.accept(
            "时刻表 "
                + shadowed.timetable().code()
                + " 与同线路较新发布的 "
                + shadowed.by().code()
                + " 时段重叠，本次不启用；请用 /fta timetable unpublish 撤下其中一张。");
      }
      Snapshot next = Snapshot.of(selection.active());
      Optional<Map<UUID, Map<Integer, String>>> plans =
          loadPlatformPlans(provider, next.timetables());
      boolean changed = !versionsOf(next).equals(versionsOf(this.snapshot));
      this.snapshot = next;
      dutyRecoveryPending = dutyStore != null;
      // 定时重载每分钟一次：表没换就不再补登缺车。提前跑完、被回收、换车中途的交路都会被当成缺车再派一辆，原车还在线上。
      if (changed) {
        ledger.resetMissedStarts();
        unboundRecoveryPending = true;
      }
      plans.ifPresent(
          loaded -> {
            if (!loaded.equals(this.platformPlans)) {
              this.platformPlans = loaded;
              platformPlansVersion.incrementAndGet();
            }
          });
      dropClaimsOutsideSnapshot(next);
      debugLogger.accept(
          "TIMETABLE_RELOAD timetables="
              + next.timetables().size()
              + " routes="
              + next.byRoute().size());
      return next.timetables().size();
    } catch (StorageException ex) {
      debugLogger.accept("TIMETABLE_RELOAD_FAILED error=" + ex.getMessage());
      return -1;
    }
  }

  /** 读各表的计划站台。计划站台只是选台偏好与站牌显示，读失败不能连累时刻表本身：告警后为空，沿用上一份 （车次 ID 不变的表照旧有计划，换过的表查不到，照常临时选台）。 */
  private Optional<Map<UUID, Map<Integer, String>>> loadPlatformPlans(
      StorageProvider provider, List<Timetable> timetables) {
    Map<UUID, Map<Integer, String>> out = new HashMap<>();
    try {
      for (Timetable timetable : timetables) {
        for (PlatformPlan plan : provider.timetables().listPlatformPlans(timetable.id())) {
          out.computeIfAbsent(plan.tripId(), key -> new HashMap<>())
              .put(plan.stopSequence(), plan.nodeId());
        }
      }
    } catch (RuntimeException ex) {
      warningLogger.accept("读取时刻表计划站台失败，沿用上一份，运行时照常选台：" + ex.getMessage());
      return Optional.empty();
    }
    Map<UUID, Map<Integer, String>> frozen = new HashMap<>();
    out.forEach((tripId, byStop) -> frozen.put(tripId, Map.copyOf(byStop)));
    return Optional.of(Map.copyOf(frozen));
  }

  /**
   * 某趟车在某个停靠点的计划站台（编表时排定，见 {@link TimetablePlatformPlanner}）。
   *
   * @param tripId 车次
   * @param stopIndex 停靠序号
   * @return 计划股道节点；不是动态站台、编表时没有空闲股道、或表是在有计划站台之前编的时为空
   */
  public Optional<String> plannedPlatform(UUID tripId, int stopIndex) {
    if (!settings.enabled() || tripId == null) {
      return Optional.empty();
    }
    return Optional.ofNullable(platformPlans.getOrDefault(tripId, Map.of()).get(stopIndex));
  }

  /**
   * 运行中的车在当前交路某个停靠点的计划站台，运行时选台偏好与站牌共用这一处。
   *
   * <p>绑了车次的车按车次查（车次不在这条交路上时没有计划）。跑出库走行的车还没有车次：走行终点与交路首班的始发是同一段停留， 编表时排的是同一条股道，按首班始发的计划。
   *
   * @param trainName 列车名
   * @param routeId 列车当前交路
   * @param stopIndex 停靠序号
   * @return 计划股道节点
   */
  @Override
  public Optional<String> plannedPlatformOf(String trainName, UUID routeId, int stopIndex) {
    if (!settings.enabled() || routeId == null) {
      return Optional.empty();
    }
    Optional<TimetableAssignment> assignment = assignmentOf(trainName);
    if (assignment.isPresent()) {
      return assignment
          .filter(bound -> routeId.equals(bound.routeId()))
          .flatMap(bound -> plannedPlatform(bound.tripId(), stopIndex));
    }
    if (isReliefRun(keyOf(trainName))) {
      return Optional.empty();
    }
    return dutyBindingOf(trainName)
        .flatMap(key -> createLegPlan(key, Optional.of(routeId), stopIndex));
  }

  /**
   * 一张表定票（含预测票）的车次在某个停靠点的计划站台。站牌给还没开出的车次标站台用。
   *
   * @param intent 票据的交路意图
   * @param stopIndex 停靠序号
   * @return 计划股道节点
   */
  public Optional<String> plannedPlatform(TicketIntent intent, int stopIndex) {
    if (!settings.enabled() || intent == null) {
      return Optional.empty();
    }
    return switch (intent.kind()) {
      case OPERATION -> Optional.ofNullable(snapshot.byId().get(intent.timetableId()))
          .flatMap(timetable -> timetable.duty(intent.dutyId()))
          .filter(duty -> intent.tripIndex() >= 0 && intent.tripIndex() < duty.tripIds().size())
          .flatMap(duty -> plannedPlatform(duty.tripIds().get(intent.tripIndex()), stopIndex));
      case RETURN -> returnTripOf(intent.key())
          .flatMap(due -> plannedPlatform(due.trip().id(), stopIndex));
        // 中途替补走行未编入原始出库行，不能把早班的计划股道交给站牌或进路。
      case CREATE -> intent.tripIndex() > 0
          ? Optional.empty()
          : legTripOfIntent(intent)
              .flatMap(due -> plannedPlatform(due.trip().id(), stopIndex))
              .or(() -> createLegPlan(intent.key(), Optional.empty(), stopIndex));
    };
  }

  /**
   * 交路意图要开的运营车次：运营票是它自己那一班；出库走行票是它要去接的那一班（交路首班，替补出库是替补的那一班）； 回库票没有。只读，供驾驶员接车核对“这张票是不是我领的那一班”。
   *
   * @param intent 票据的交路意图
   * @return 车次；回库票、时刻表或交路已不存在时为空
   */
  public Optional<DueTrip> tripOfIntent(TicketIntent intent) {
    if (intent == null || intent.kind() == RouteOperationType.RETURN) {
      return Optional.empty();
    }
    return tripOfIntent(snapshot, intent);
  }

  /** 一次票据判断只读同一份发布快照，避免换表期间拼接旧车次和新出库索引。 */
  private static Optional<DueTrip> tripOfIntent(Snapshot active, TicketIntent intent) {
    Timetable timetable = active.byId().get(intent.timetableId());
    if (timetable == null) {
      return Optional.empty();
    }
    return timetable
        .duty(intent.dutyId())
        .filter(duty -> intent.tripIndex() < duty.tripIds().size())
        .flatMap(duty -> timetable.trip(duty.tripIds().get(intent.tripIndex())))
        .map(trip -> dueTrip(timetable, trip, intent.key()));
  }

  /**
   * 出入库票自身的带客展示车次，供派车绑定与未派发取消使用。
   *
   * <p>与驾驶员接车使用的 {@link #tripOfIntent} 分开：出库展示行不是要接的运营首班。中途替补出库也不复用最初的展示行，避免取消已经完成的原始出库。
   *
   * @param intent 票据的交路意图
   * @return 对应的展示车次；运营票、中途替补或纯走行段为空
   */
  public Optional<DueTrip> legTripOfIntent(TicketIntent intent) {
    if (intent == null
        || intent.kind() == RouteOperationType.OPERATION
        || (intent.kind() == RouteOperationType.CREATE && intent.tripIndex() > 0)) {
      return Optional.empty();
    }
    return legTripOf(intent.key(), intent.kind());
  }

  /**
   * 一个停靠点的计划。
   *
   * @param stopSequence 停靠序号
   * @param stationCode 站码（只有车站本体节点才有）
   * @param nodeId 调度图节点
   * @param stops 是否停车（不是通过）
   * @param arrival 计划到达
   * @param departure 计划发车
   */
  public record PlannedStop(
      int stopSequence,
      Optional<String> stationCode,
      Optional<String> nodeId,
      boolean stops,
      Optional<Instant> arrival,
      Optional<Instant> departure) {}

  /**
   * 一趟车次某一天的停靠表。
   *
   * @param tripId 车次 ID
   * @param tripCode 车次号（表里的写法）
   * @param routeId 交路
   * @param routeCode 交路代码
   * @param stops 各停靠点
   */
  public record TripPlan(
      UUID tripId, String tripCode, UUID routeId, String routeCode, List<PlannedStop> stops) {
    public TripPlan {
      stops = stops == null ? List.of() : List.copyOf(stops);
    }
  }

  /**
   * 一趟车次某一天的停靠表与各站计划时刻（只读，不看时间窗）；时刻表未发布或没有这个车次时为空。
   *
   * @param tripCode 车次号（不分大小写）
   */
  public Optional<TripPlan> tripPlan(UUID timetableId, String tripCode, LocalDate serviceDate) {
    Timetable timetable = timetableId == null ? null : snapshot.byId().get(timetableId);
    if (timetable == null || tripCode == null || serviceDate == null) {
      return Optional.empty();
    }
    Optional<TimetableTrip> tripOpt = timetable.tripByCode(tripCode.trim());
    if (tripOpt.isEmpty()) {
      return Optional.empty();
    }
    TimetableTrip trip = tripOpt.get();
    Optional<TimetableRoutePlan> plan = timetable.tripPlan(trip);
    if (plan.isEmpty()) {
      return Optional.empty();
    }
    List<PlannedStop> stops = new ArrayList<>();
    for (TimetableStop stop : plan.get().stops()) {
      stops.add(
          new PlannedStop(
              stop.stopSequence(),
              stop.stationCode(),
              stop.nodeId(),
              stop.passType() != RouteStopPassType.PASS,
              timetable.scheduledArrival(trip, stop.stopSequence(), serviceDate),
              timetable.scheduledDeparture(trip, stop.stopSequence(), serviceDate)));
    }
    return Optional.of(
        new TripPlan(trip.id(), trip.tripCode(), trip.routeId(), plan.get().routeCode(), stops));
  }

  /**
   * 这一车次的列车从哪个车库出车：线路首站就是车库，或它是某个交路的首班、交路有出库走行。只读。
   *
   * @return 车库节点；车次由终点站待命车接班、或查不到时为空
   */
  public Optional<String> depotOriginOf(UUID timetableId, String tripCode) {
    Timetable timetable = timetableId == null ? null : snapshot.byId().get(timetableId);
    if (timetable == null || tripCode == null) {
      return Optional.empty();
    }
    Optional<TimetableTrip> trip = timetable.tripByCode(tripCode);
    if (trip.isEmpty()) {
      return Optional.empty();
    }
    Optional<TimetableRoutePlan> plan = timetable.tripPlan(trip.get());
    if (plan.isPresent() && startsAtDepot(plan.get())) {
      return Optional.of(plan.get().depotNodeId().orElse(plan.get().originNodeId()));
    }
    UUID tripId = trip.get().id();
    return trip.get()
        .dutyId()
        .flatMap(timetable::duty)
        .filter(
            duty ->
                duty.createRouteId().isPresent()
                    && !duty.tripIds().isEmpty()
                    && duty.tripIds().get(0).equals(tripId))
        .map(VehicleDuty::startDepotNodeId)
        .filter(depot -> !depot.isBlank());
  }

  /**
   * 出库走行终点的计划站台：走行没有车次，它的终点与首班始发是同一段停留，按首班始发的计划。
   *
   * @param routeId 车正在跑的交路；为空时按交路的出库走行线路
   */
  private Optional<String> createLegPlan(DutyKey key, Optional<UUID> routeId, int stopIndex) {
    Timetable timetable = snapshot.byId().get(key.timetableId());
    if (timetable == null) {
      return Optional.empty();
    }
    return timetable
        .duty(key.dutyId())
        .filter(
            duty ->
                duty.createRouteId()
                    .filter(create -> routeId.map(create::equals).orElse(true))
                    .flatMap(timetable::routePlan)
                    .filter(plan -> plan.stops().size() - 1 == stopIndex)
                    .isPresent())
        .flatMap(duty -> plannedPlatform(duty.tripIds().get(0), 0));
  }

  /**
   * 计划站台的内容版本。
   *
   * <p>只在 {@link #reload} 读到的计划表与上一份不同时递增；60 秒一次的周期刷新即使内容没变也不会让外部缓存误判。
   *
   * @return 单调递增的版本号；服务启动后从未加载成功时为 0
   */
  public long platformPlansVersion() {
    return platformPlansVersion.get();
  }

  /** 当前缓存里的已发布时刻表。 */
  public List<Timetable> publishedTimetables() {
    return snapshot.timetables();
  }

  /** 哪些 route 正处于按表运行。 */
  public Set<UUID> managedRoutes() {
    return snapshot.byRoute().keySet();
  }

  /** 该 route 是否按表运行。 */
  public boolean managed(UUID routeId) {
    return settings.enabled() && routeId != null && snapshot.byRoute().containsKey(routeId);
  }

  @Override
  public Optional<Instant> scheduledDepartureAt(StationStopEvent event) {
    Settings current = settings;
    if (!current.enabled() || event == null) {
      return Optional.empty();
    }
    String key = keyOf(event.trainName());
    if (key == null) {
      return Optional.empty();
    }
    if (unscheduled(event.trainName())) {
      // 叫来的车不进时刻表：此前（叫车前）留下的车次绑定一并解开，免得它按别人的时刻扣车。
      if (matcher.get(key).isPresent()) {
        matcher.release(key, "unscheduled-train");
        closeDelays(key, event.trainName(), "unscheduled-train");
      }
      return Optional.empty();
    }
    UUID routeId = event.routeUuid().orElse(null);
    TimetableAssignment existing = matcher.get(key).orElse(null);
    // 解绑判定必须先于"本 route 有没有表"的判定：改派到一条没有时刻表的交路同样是换了任务，
    // 此时若把旧绑定留着，等这辆车绕回原交路时会拿上一圈的车次继续算时刻，而它已经是下一圈了。
    if (existing != null && !existing.routeId().equals(routeId)) {
      matcher.release(key, "route-changed");
      closeDelays(key, event.trainName(), "route-changed");
      existing = null;
    } else if (existing != null
        && event.stopIndex() == 0
        && !matcher.stillWaitingAtOrigin(existing, event, current, snapshot)) {
      // 回到起点就是新的一趟车。不在这里重新匹配的话，同一条 route 上连续接班的列车会一直用第一趟的时刻，
      // 交路进度也永远停在第一班——"每辆车最终都会回库"就失去了推进它的事件。
      // 但"还在起点等点"不算回到起点：门控每秒问一次，扣留期间反复解绑重绑只会刷日志、扫全表。
      // 旧绑定由重新匹配换掉：匹配到的还是同一班（晚点超过容差、仍在起点）就原样保留。
      existing = null;
    }
    if (routeId == null) {
      return Optional.empty();
    }
    List<Timetable> timetables = snapshot.byRoute().get(routeId);
    if (timetables == null || timetables.isEmpty()) {
      return Optional.empty();
    }
    // 复走首班只负责送车。续班派发会用票据精确绑定，沿途不能按时刻认领已取消的原车次。
    if (existing == null && isReliefRun(key)) {
      return Optional.empty();
    }
    TimetableAssignment assignment =
        existing != null ? existing : assign(key, routeId, timetables, event, current).orElse(null);
    if (assignment == null) {
      return Optional.empty();
    }
    return resolveTimetable(assignment)
        .flatMap(
            timetable ->
                timetable
                    .tripByCode(assignment.tripCode())
                    .flatMap(
                        trip ->
                            timetable.scheduledDeparture(
                                trip, event.stopIndex(), assignment.serviceDate())));
  }

  /**
   * 这辆车还能不能被复用去跑下一班运营车次。
   *
   * <p>这是车辆交路边界在运行期的唯一执行点，也是"每辆车最终都会回库"这条不变量不被 "恰好还有下一班"绕过的保证。语义刻意只有一条：<b>duty 的班次余额用完了就不准再接</b>。
   *
   * <p>返回 {@code false} 不会把车送回库——那仍然由 {@code ReclaimManager} 完成。本方法只是让它 停止接班，从而落进 reclaim 的闲置回收窗口。
   *
   * @param trainName 列车名
   * @return 允许复用返回 true；未启用按表运行、或该车不受时刻表管辖时同样返回 true（完全透明）
   */
  public boolean allowsLayoverReuse(String trainName) {
    Settings current = settings;
    if (!current.enabled()) {
      return true;
    }
    String key = keyOf(trainName);
    return key == null || ledger.allowsLayoverReuse(key, trainName);
  }

  /**
   * 这辆车现在能不能被带回车库——表定回库票与 {@code ReclaimManager} 的回收共用这一个判据。
   *
   * <p>这是 {@link #allowsLayoverReuse} 的镜像：交路还有余额的车不准被带走，否则会把正等着跑下一班的车送回车库，后面的班次就开了天窗。
   * 没有交路进度的车（自由运行、或本来就不受时刻表管辖）照常可回。
   *
   * <p>例外是<b>交路已经断了</b>：剩下的班次全都过了发车容差，也没有一张票还在等这辆车，再也不会有人派它。不放行的话它会被自己交路的回库票
   * 永远拒绝、又被回收绕开，只能在终点等兜底销毁。
   *
   * @param trainName 列车名
   * @return 允许回库返回 true；未启用按表运行、或该车不受时刻表管辖时同样返回 true
   */
  public boolean allowsReturn(String trainName) {
    Settings current = settings;
    if (!current.enabled()) {
      return true;
    }
    String key = keyOf(trainName);
    if (key == null) {
      return true;
    }
    Optional<DutyProgress> progress = ledger.progressOf(key).filter(p -> !p.exhausted());
    if (progress.isPresent() && continuationLost(key, progress.get(), current)) {
      debugLogger.accept(
          "TIMETABLE_DUTY_CONTINUATION_LOST train="
              + trainName
              + " duty="
              + progress.get().describe()
              + " action=allow-return");
      return true;
    }
    return ledger.allowsReturn(key, trainName);
  }

  /**
   * 闲置回收是不是该等这辆车自己交路的带客回库班：回库班还没开、也没过发车容差，车又正停在它的起点站。
   *
   * <p>终点站常有开往不同车库的几条回库线路，回收若抢在回库班前面把车带走、又挑了别的线路，车就开去了别的车库，
   * 站牌照交路写的终点也成了错的。等的期间回库班的票会把车带走；过了容差还没开成、或车不在它的起点站（票接不到它）时不等， 照常回收（{@link #returnRouteOf}
   * 让回收优先走它这条线路）。
   *
   * <p>与 {@link #nextDepartureOf} 共用 {@link #returnLegAhead}，但不认“票还在等”：回收的等待必须有时刻上的尽头。
   *
   * @param trainName 列车名
   * @param locationNodeId 车停的节点
   * @return 应当等回库班时为 true
   */
  public boolean awaitsOwnReturnAt(String trainName, String locationNodeId) {
    Settings current = settings;
    if (!current.enabled() || !current.spawnEnabled()) {
      return false;
    }
    String key = keyOf(trainName);
    String here = TimetableConflictChecker.groupOf(locationNodeId);
    if (key == null || here.isEmpty() || ledger.isRetired(key)) {
      return false;
    }
    return ledger
        .progressOf(key)
        .flatMap(progress -> returnLegAhead(key, progress, current, false))
        .flatMap(due -> due.timetable().tripPlan(due.trip()))
        .filter(
            plan -> here.equalsIgnoreCase(TimetableConflictChecker.groupOf(plan.originNodeId())))
        .isPresent();
  }

  /** 没绑交路的车只能接交路的首班：往后看这么久之内有没有首班从它停的地方发车。 */
  static final Duration UNBOUND_FIRST_TRIP_HORIZON = Duration.ofMinutes(10);

  /**
   * 停在这里的车按表再也没有活：回收据此立即带走它（回不了库就原地销毁），不等闲置上限，也不过回库闸。
   *
   * <p>只认时刻表确知的情形，查不清（表或交路找不到、进度与绑定对不上）一律当作还有活：
   *
   * <ul>
   *   <li>被换下来的车；
   *   <li>绑着交路：还没跑的班次里没有一班从这里发车、又还赶得上（没过发车容差，或票还在等它）；交路跑完了，也没有从这里出发、没过容差的带客回库班；
   *   <li>没绑交路、刚跑完的是由时刻表出票的交路：{@link #UNBOUND_FIRST_TRIP_HORIZON} 之内（含过了计划还没过容差的）没有一个交路的首班从这里发车。
   * </ul>
   *
   * <p>叫来的车不归时刻表管，不在这里判；只扣车不出票时没有“这辆车接哪一班”的对应关系，同样不判。
   *
   * @param trainName 列车名
   * @param locationNodeId 车停的节点
   * @param routeId 车刚跑完的交路（{@code FTA_ROUTE_ID}）；只用于没绑交路的车
   * @return 确知没有活时为 true
   */
  public boolean idleForGoodAt(String trainName, String locationNodeId, Optional<UUID> routeId) {
    Settings current = settings;
    if (!current.enabled() || !current.spawnEnabled() || unscheduled(trainName)) {
      return false;
    }
    String key = keyOf(trainName);
    String here = TimetableConflictChecker.groupOf(locationNodeId);
    if (key == null || here.isEmpty()) {
      return false;
    }
    if (ledger.isRetired(key)) {
      return true;
    }
    Optional<DutyKey> binding = ledger.bindingOf(key);
    if (binding.isEmpty()) {
      return routeId != null
          && routeId.filter(this::managed).isPresent()
          && !firstTripSoonAt(here, current);
    }
    return !dutyWorkAt(key, binding.get(), here, current);
  }

  /** 绑着交路的车在这里还有没有活；查不清时当作有。 */
  private boolean dutyWorkAt(String key, DutyKey dutyKey, String here, Settings current) {
    Timetable timetable = snapshot.byId().get(dutyKey.timetableId());
    Optional<VehicleDuty> duty =
        timetable == null ? Optional.empty() : timetable.duty(dutyKey.dutyId());
    Optional<DutyProgress> progress = ledger.progressOf(key);
    if (duty.isEmpty() || progress.filter(p -> !p.dutyId().equals(dutyKey.dutyId())).isPresent()) {
      return true;
    }
    BoundDuty bound = new BoundDuty(dutyKey, timetable, duty.get().tripIds());
    int next = progress.map(DutyProgress::assignedTrips).orElse(0);
    for (int index = next; index < bound.tripIds().size(); index++) {
      Optional<TimetableTrip> trip = bound.trip(index);
      Optional<TimetableRoutePlan> plan = trip.flatMap(timetable::tripPlan);
      if (plan.isEmpty()) {
        return true;
      }
      // 跳过前面接不上的班次也行：交路进度按接到的那一班的位置推进，前面那几班的票随之不再等它。
      if (startsAt(plan.get(), here)
          && (!overdue(bound, trip.get(), current) || ticketWaiting(bound, index))) {
        return true;
      }
    }
    return progress
        .flatMap(p -> returnLegAhead(key, p, current, false))
        .flatMap(due -> due.timetable().tripPlan(due.trip()))
        .filter(plan -> startsAt(plan, here))
        .isPresent();
  }

  /** 前后一段时间内有没有哪个交路的首班从这个站台组发车（没归属交路的车次也算）。 */
  private boolean firstTripSoonAt(String here, Settings current) {
    Instant now = clock.get();
    for (DueTrip due :
        tripsBetween(now.minus(current.assignTolerance()), now.plus(UNBOUND_FIRST_TRIP_HORIZON))) {
      boolean first =
          due.trip()
              .dutyId()
              .flatMap(due.timetable()::duty)
              .map(VehicleDuty::tripIds)
              .map(ids -> !ids.isEmpty() && ids.get(0).equals(due.trip().id()))
              .orElse(true);
      if (first
          && due.timetable().tripPlan(due.trip()).filter(p -> startsAt(p, here)).isPresent()) {
        return true;
      }
    }
    return false;
  }

  /** 这条线路的起点在不在这个站台组。 */
  private static boolean startsAt(TimetableRoutePlan plan, String group) {
    return group.equalsIgnoreCase(TimetableConflictChecker.groupOf(plan.originNodeId()));
  }

  /**
   * 闲置回收把这辆车派走了。走的是它交路自己的回库线路时，就算跑了带客回库班（绑上那一班，站牌不再列它、回库票不再等它）； 走的是别的线路时，车离开了交路（解绑，回库票同样不再等它）。
   *
   * @param trainName 派走前的列车名
   * @param routeId 回收走的线路
   */
  public void reclaimed(String trainName, UUID routeId) {
    if (!settings.enabled() || routeId == null) {
      return;
    }
    Optional<DutyKey> bound = dutyBindingOf(trainName);
    if (bound.isEmpty()) {
      return;
    }
    if (returnRouteOf(trainName).filter(routeId::equals).isPresent()) {
      DutyKey key = bound.get();
      bindDispatchedTrip(
          trainName,
          new TicketIntent(
              key.timetableId(), key.dutyId(), key.serviceDate(), RouteOperationType.RETURN, 0),
          Optional.empty());
      debugLogger.accept(
          "TIMETABLE_RECLAIM_AS_RETURN_LEG train=" + trainName + " duty=" + key.describe());
      return;
    }
    // 只解交路，不动车次绑定：车跑完的那一趟照旧算跑完，不按“半路离开”给剩下的站登记取消。
    String key = keyOf(trainName);
    handOverDuty(key, trainName, "reclaimed");
    ledger.release(key, trainName, "reclaimed");
  }

  /**
   * 这辆车所绑交路的回库线路：回收要带走它时先试这一条，回到按表该回的车库。
   *
   * @param trainName 列车名
   * @return 回库线路；没有绑交路、或交路没有回库线路时为空
   */
  public Optional<UUID> returnRouteOf(String trainName) {
    if (!settings.enabled()) {
      return Optional.empty();
    }
    return ledger
        .bindingOf(keyOf(trainName))
        .flatMap(
            key ->
                Optional.ofNullable(snapshot.byId().get(key.timetableId()))
                    .flatMap(timetable -> timetable.duty(key.dutyId())))
        .flatMap(VehicleDuty::returnRouteId);
  }

  /**
   * 停在正线折返点（区间路径点，不是车站也不是车库）的车能不能立即回收。
   *
   * <p>车停在正线上会挡同一股道的后车，不能像在站台上那样等闲置上限或交路末班过期。只管由时刻表出票的交路（{@code routeId}
   * 是它刚跑完的那一趟）：自由运行的线路、只扣车不出票的模式下，接哪一班由间隔出票决定，没有交路上的对应关系可判，照旧交给闲置回收。 由时刻表出票时以下情形都没有对应关系，放行：
   *
   * <ul>
   *   <li>本交路的<b>下一班</b>已过了发车容差、它的票也不在了：再下一次回到这个折返点发车要等一整个往返，停在正线上等那么久会一直挡着后车；
   *   <li>{@link #allowsReturn} 放行的情形：没绑交路（例如重启后账本丢了）、交路已跑完、剩下的班次全都作废。
   * </ul>
   *
   * <p>先判下一班：下一班还接得上时才落到 {@link #allowsReturn}，它记的 {@code TIMETABLE_RETURN_DENIED} 才名副其实。
   *
   * @param trainName 列车名
   * @param routeId 列车刚跑完的交路；缺失视为不由时刻表出票
   * @return 允许立即回收返回 true
   */
  public boolean allowsReturnFromMainlineTurnback(String trainName, Optional<UUID> routeId) {
    Settings current = settings;
    if (!current.spawnEnabled() || routeId.filter(this::managed).isEmpty()) {
      return false;
    }
    String key = keyOf(trainName);
    Optional<DutyProgress> progress = ledger.progressOf(key).filter(p -> !p.exhausted());
    if (progress.isPresent() && nextTripMissed(key, progress.get(), current)) {
      debugLogger.accept(
          "TIMETABLE_DUTY_NEXT_TRIP_MISSED train="
              + trainName
              + " duty="
              + progress.get().describe()
              + " action=allow-mainline-return");
      return true;
    }
    return allowsReturn(trainName);
  }

  /**
   * 严重晚点提前换车的余量：当前晚点超过发车容差再加这么多，才判定追赶也赶不上下一班。
   *
   * <p>停站压缩与放宽线路限速每趟大约能追回一到两分钟；超出这段的晚点到终点时下一班的票已经作废，早一点换车，替补车就早一点出库。
   */
  static final Duration VACATE_MARGIN = Duration.ofSeconds(120);

  /**
   * 替补算准点的宽限：替补车至多比计划出库时刻晚这么多出库。
   *
   * <p>出票每隔几秒才检查一次，两次检查相隔更久（{@code spawn.tick-interval-ticks} 调大、服务器卡顿）时按实际相隔放宽，至多 {@link
   * #REPLACEMENT_CHECK_GAP_LIMIT}：计划出库时刻落在两次检查之间的那一班不能因此被当成来不及。
   */
  static final Duration REPLACEMENT_ISSUE_GRACE = Duration.ofSeconds(15);

  /** 按两次出票检查的实际相隔放宽准点宽限的上限。 */
  static final Duration REPLACEMENT_CHECK_GAP_LIMIT = Duration.ofSeconds(60);

  /** 上一次 {@link #replacementsDue} 的时刻：替补的准点宽限按两次检查的实际相隔放宽。只在主线程读写。 */
  private Instant lastReplacementCheck;

  /**
   * 替补车计划：空缺交路的第 {@code tripIndex} 班由一辆新车接，它走出库线路 {@code createRouteId} 从车库开到那一班的起点。
   *
   * @param timetable 所属时刻表
   * @param duty 空缺的交路
   * @param key 交路身份
   * @param tripIndex 替补车接起的那一班（交路内 0 起）
   * @param trip 那一班
   * @param createRouteId 替补车的出库线路
   * @param issueAt 按计划该出库的时刻（计划发车 − 走行 − 就绪），至多过去 {@link #REPLACEMENT_ISSUE_GRACE}
   * @param latestIssue 出库票的到期时刻（计划出库 + 准点宽限）：票出了以后在车库口被挡到赶不上准点就作废，空缺退回、按准点改接后面的班次
   * @param departure 那一班的计划发车
   */
  public record Replacement(
      Timetable timetable,
      VehicleDuty duty,
      DutyKey key,
      int tripIndex,
      TimetableTrip trip,
      UUID createRouteId,
      Instant issueAt,
      Instant latestIssue,
      Instant departure) {

    /**
     * 替补车的出库走行，与交路自己的出库票同一形状；票面时刻取计划出库与现在的较晚者——出票检查常常落在计划出库时刻之后几秒， 按过去的时刻出票，它的到期也会按过去算。
     *
     * @param now 出票时刻
     * @return 出库走行
     */
    public DueLeg leg(Instant now) {
      Instant at = now != null && now.isAfter(issueAt) ? now : issueAt;
      return new DueLeg(
          timetable, duty, RouteOperationType.CREATE, createRouteId, key.serviceDate(), at);
    }
  }

  /** 归属读取失败时保留待发游标和重试票，恢复后才能排除旧车已经接班的可能。 */
  public boolean dutyRecoveryPending() {
    return dutyRecoveryPending;
  }

  /** 仅当首次加载或换表后需要登记在途空缺时才向派车器索取无周期出库服务。 */
  public boolean needsUnboundRecovery() {
    return unboundRecoveryPending && !dutyRecoveryPending;
  }

  /** 只提供无周期出库服务时，不能假定其他线路也有可用的发车服务。 */
  public void recoverUnboundDuties(Set<UUID> createRoutes, Instant now) {
    recoverUnboundDuties(createRoutes, createRoutes, now);
  }

  /**
   * 恢复车辆归属后，仅在开服或换表时登记一次在途空缺。没有完整发车计划时保留待恢复状态。
   *
   * <p>独立出库仍只认按运营调度的 CREATE。首班兼出库的交路则只接后续班次，要求现场确认 CRET 且原首班没有待发票。
   * 先按服务日排除不在途的交路，避免对全日车次逐个查线路或分配时间对象。
   *
   * @param createRoutes 无周期出库服务
   * @param spawnRoutes 本次发车计划中的全部服务
   * @param now 当前时间
   */
  public void recoverUnboundDuties(Set<UUID> createRoutes, Set<UUID> spawnRoutes, Instant now) {
    if (!settings.enabled()
        || !settings.spawnEnabled()
        || spawnRoutes.isEmpty()
        || now == null
        || !needsUnboundRecovery()) {
      return;
    }
    unboundRecoveryPending = false;
    ledger.resetMissedStarts();
    for (Timetable timetable : snapshot.timetables()) {
      LocalDate today = LocalDate.ofInstant(now, timetable.zoneId());
      for (int offset : SERVICE_DATE_OFFSETS) {
        LocalDate day = today.plusDays(offset);
        long elapsed = now.getEpochSecond() - day.atStartOfDay(timetable.zoneId()).toEpochSecond();
        for (VehicleDuty duty : timetable.duties()) {
          if (duty.plannedStartSecondOfDay() > elapsed || elapsed >= duty.plannedEndSecondOfDay()) {
            continue;
          }
          DutyKey key = new DutyKey(timetable.id(), duty.id(), day);
          if (ledger.isVacant(key)
              || ledger.holderOf(key).isPresent()
              || pendingTicket.test(
                  new TicketIntent(timetable.id(), duty.id(), day, RouteOperationType.CREATE, 0))) {
            continue;
          }
          if (duty.createRouteId().isPresent()) {
            if (createRoutes.contains(duty.createRouteId().get())) {
              ledger.registerUnbound(key, duty, 0, now);
            }
          } else if (missedFirstCret(timetable, duty, key, spawnRoutes, now)) {
            var replacement = replacementFor(key, 1, now, settings);
            if (replacement.filter(r -> spawnRoutes.contains(r.createRouteId())).isPresent()) {
              ledger.registerUnbound(key, duty, 1, now);
            }
            if (requiresOriginalStock(timetable, duty)) {
              ledger.markMissedStart(key);
            }
          }
        }
      }
    }
  }

  /** 后续只要有独立出库、外部接入或起点不明，就不能断言整条交路都没有车底。仅恢复时检查一次。 */
  private boolean requiresOriginalStock(Timetable table, VehicleDuty duty) {
    for (int i = 1; i < duty.tripIds().size(); i++) {
      var plan = table.trip(duty.tripIds().get(i)).flatMap(table::tripPlan);
      if (plan.isEmpty() || plan.get().external() || startsAtDepot(plan.get())) {
        return false;
      }
    }
    return true;
  }

  /**
   * 只拦截冷启动前已经断开的续班与回库。晚加载的原车接回交路后立即放行，正常失车仍走空缺、替补和取消流程。
   *
   * @param intent 出票层的服务日交路与班次
   * @return 本次启动已确认没有可接车底且暂未恢复
   */
  public boolean missingColdStartStock(TicketIntent intent) {
    if (intent == null
        || intent.kind() == RouteOperationType.CREATE
        || (intent.kind() == RouteOperationType.OPERATION && intent.tripIndex() == 0)) {
      return false;
    }
    return ledger.missingColdStartStock(intent.key());
  }

  /** 首班在出票层统一按运营票跟踪（包括带客 CREATE）。只有首班且仍有回库任务的交路也要识别。 */
  private boolean missedFirstCret(
      Timetable table, VehicleDuty duty, DutyKey key, Set<UUID> spawnRoutes, Instant now) {
    if (duty.tripIds().isEmpty()
        || !DutyCoupling.NONE.equals(duty.coupling())
        || pendingTicket.test(
            new TicketIntent(
                table.id(), duty.id(), key.serviceDate(), RouteOperationType.OPERATION, 0))) {
      return false;
    }
    var first = table.trip(duty.tripIds().getFirst());
    if (first.isEmpty()
        || !spawnRoutes.contains(first.get().routeId())
        || !table.departureOnServiceDay(first.get(), key.serviceDate()).isBefore(now)) {
      return false;
    }
    return table
        .tripPlan(first.get())
        .filter(plan -> !plan.external() && plan.kind() != RouteOperationType.RETURN)
        .filter(plan -> startsWithCret(plan).orElse(false))
        .isPresent();
  }

  /**
   * 出票侧每轮问一次：该派哪些替补车。
   *
   * <p>顺带做三件事：下一班晚过晚点上限（{@link Settings#maxDelay()}）还没开出的车，不论有没有替补，从交路上解下，替补赶不上的班次当场取消；
   * 接不上下一班（过了容差、票也不在了）、而替补车能准点接上它后面某一班的车，同样解下；剩下的班次全都过了容差的空缺撤销。 每个空缺同时只派一辆（出库票在路上时不再派），替补车绑上交路即填上。
   *
   * <p>替补只接能准点接上的那一班（{@link #replacementFor}），出库票按那一班的计划出库时刻发出：开服时多个交路同时空缺，替补也按各自的计划出库时刻错开，
   * 不在同一轮一起出库。替补跳过的、还没到发车时刻的班次当即取消，站牌不再挂着等一辆不会来的车。
   *
   * @param now 调度层当前时间
   * @return 这一轮要发出的替补出库票
   */
  public List<Replacement> replacementsDue(Instant now) {
    return replacementsDue(now, route -> true);
  }

  /**
   * 每轮只登记一张最早到期且仍能出库的替补票。常规出库或替补重试已占用本轮时，仍更新晚点、空缺和取消状态。
   *
   * @param canIssue 该线路本轮有发车服务和可用名额，缺少服务的交路不阻塞其他候选
   */
  public List<Replacement> replacementsDue(Instant now, Predicate<UUID> canIssue) {
    Settings current = settings;
    if (!current.enabled() || !current.spawnEnabled() || now == null) {
      return List.of();
    }
    if (dutyRecoveryPending) {
      return List.of();
    }
    List<Replacement> out = replacementsDueAt(now, current, canIssue);
    lastReplacementCheck = now;
    return out;
  }

  private List<Replacement> replacementsDueAt(
      Instant now, Settings current, Predicate<UUID> canIssue) {
    // 这一轮因晚点超限换下、解下时已经取消过的交路：下面的空缺循环不再走一遍。
    Set<DutyKey> cancelledNow = new HashSet<>();
    for (Map.Entry<String, DutyKey> bound : ledger.bindings().entrySet()) {
      String key = bound.getKey();
      Optional<DutyProgress> progress = ledger.progressOf(key).filter(p -> !p.exhausted());
      if (progress.isEmpty()) {
        continue;
      }
      OptionalLong late = lateBeyondCap(key, progress.get(), now, current);
      if (late.isPresent()) {
        // 续班票等本交路的车没有时限（awaitsOwnVehicle）：不设上限的话，一辆卡住的车会让这一班的票一直挂着、后面的班次一路拖晚。
        String trainName = ledger.displayName(key);
        String reason = "late-" + late.getAsLong() + "s";
        ledger
            .vacate(key, trainName, reason, now)
            .ifPresent(
                vacancy -> {
                  cancelUncoverable(vacancy, trainName, reason, now, current);
                  cancelledNow.add(vacancy.key());
                });
      } else if (nextTripMissed(key, progress.get(), current)
          && replacementFor(bound.getValue(), progress.get().assignedTrips(), now, current)
              .isPresent()) {
        ledger.vacate(key, ledger.displayName(key), "next-trip-missed", now);
      }
    }
    Optional<Replacement> next = Optional.empty();
    String replaced = "";
    for (DutyLedger.Vacancy vacancy : ledger.vacancies()) {
      if (vacancy.replacementIndex() >= 0) {
        // 在途的替补：它要接的那一班过了容差还没绑上，出库票多半已经丢了（票据追踪重置、发车复位），退回待派。
        if (tripDeadline(vacancy.key(), vacancy.replacementIndex(), current)
            .filter(deadline -> deadline.isAfter(now))
            .isPresent()) {
          continue;
        }
        ledger.clearReplacement(vacancy.key(), vacancy.replacementIndex());
      }
      if (!anyTripLeft(vacancy, now, current)) {
        ledger.dropVacancy(vacancy.key(), "remaining-trips-expired");
        continue;
      }
      Optional<Replacement> planned =
          replacementFor(vacancy.key(), vacancy.fromIndex(), now, current);
      // 替补跳过的班次（来不及准点）此刻就登记取消；只取消还没过发车容差的（过了容差的票早已作废），不回头补记早已过去的班次。
      if (!cancelledNow.contains(vacancy.key())) {
        boolean unbound = vacancy.retiredTrain().isBlank();
        cancelSkipped(
            vacancy,
            planned,
            Optional.of(now.minus(current.assignTolerance())),
            unbound
                ? TripCancellations.Reason.NOT_DISPATCHED
                : TripCancellations.Reason.VEHICLE_REMOVED,
            unbound ? Optional.empty() : Optional.of(vacancy.retiredTrain()),
            "duty-vacant:" + vacancy.reason());
      }
      if (planned.isPresent()
          && !planned.get().issueAt().isAfter(now)
          && (next.isEmpty() || ISSUE_ORDER.compare(planned.get(), next.get()) < 0)
          && canIssue.test(planned.get().createRouteId())) {
        next = planned;
        replaced = vacancy.retiredTrain();
      }
    }
    if (next.isEmpty()) {
      return List.of();
    }
    Replacement replacement = next.get();
    ledger.markReplacement(replacement.key(), replacement.tripIndex());
    debugLogger.accept(
        "TIMETABLE_DUTY_REPLACEMENT duty="
            + replacement.duty().dutyCode()
            + " trip="
            + replacement.trip().tripCode()
            + " tripIndex="
            + replacement.tripIndex()
            + " createRoute="
            + replacement.createRouteId()
            + " plannedDeparture="
            + replacement.departure()
            + " replaced="
            + replaced);
    return List.of(replacement);
  }

  private static final Comparator<Replacement> ISSUE_ORDER =
      Comparator.comparing(Replacement::latestIssue)
          .thenComparing(Replacement::departure)
          .thenComparing(r -> r.key().dutyId());

  /**
   * 替补车的出库票作废了（没派出车就过了容差）：那一班不再有车在路上，空缺退回待派，下一轮再为后面的班次试。
   *
   * @param intent 出库票的交路意图
   */
  public void replacementAbandoned(TicketIntent intent) {
    if (intent != null && intent.kind() == RouteOperationType.CREATE) {
      ledger.clearReplacement(intent.key(), intent.tripIndex());
    }
  }

  /**
   * 这辆车是不是被换下来的：交路已交给替补车，它再也没有班可跑，回收应当尽快把它带走，不占着站台等闲置上限。
   *
   * @param trainName 列车名
   * @return 被换下来的车返回 true
   */
  public boolean retiredFromDuty(String trainName) {
    return settings.enabled() && ledger.isRetired(keyOf(trainName));
  }

  /**
   * 交路下一班（进度之后的第一班）晚过计划发车的秒数，只在达到晚点上限时给出：车还没开出这一班（开出即推进进度）， 票在不在都算。
   *
   * @return 晚点秒数；没设上限、没到上限、查不到交路或下一班时为空
   */
  private OptionalLong lateBeyondCap(
      String key, DutyProgress progress, Instant now, Settings current) {
    if (current.maxDelay().isZero()) {
      return OptionalLong.empty();
    }
    int next = progress.assignedTrips();
    return boundDuty(key, progress)
        .flatMap(
            duty ->
                duty.trip(next)
                    .map(
                        trip ->
                            Duration.between(
                                    duty.timetable()
                                        .departureOnServiceDay(trip, duty.key().serviceDate()),
                                    now)
                                .getSeconds()))
        .filter(late -> late >= current.maxDelay().getSeconds())
        .map(OptionalLong::of)
        .orElse(OptionalLong.empty());
  }

  /** 当前空缺的交路数（诊断用）。 */
  public int vacantDutyCount() {
    return ledger.vacancies().size();
  }

  /** 交路里第 {@code index} 班的发车容差截止时刻；查不到时为空。 */
  private Optional<Instant> tripDeadline(DutyKey key, int index, Settings current) {
    Timetable timetable = snapshot.byId().get(key.timetableId());
    if (timetable == null) {
      return Optional.empty();
    }
    return timetable
        .duty(key.dutyId())
        .map(VehicleDuty::tripIds)
        .filter(ids -> index >= 0 && index < ids.size())
        .flatMap(ids -> timetable.trip(ids.get(index)))
        .map(
            trip ->
                timetable
                    .departureOnServiceDay(trip, key.serviceDate())
                    .plus(current.assignTolerance()));
  }

  /** 空缺交路还有没有没过容差的班次。 */
  private boolean anyTripLeft(DutyLedger.Vacancy vacancy, Instant now, Settings current) {
    Timetable timetable = snapshot.byId().get(vacancy.key().timetableId());
    if (timetable == null) {
      return false;
    }
    List<UUID> ids =
        timetable.duty(vacancy.key().dutyId()).map(VehicleDuty::tripIds).orElse(List.of());
    for (int j = Math.max(0, vacancy.fromIndex()); j < ids.size(); j++) {
      Optional<TimetableTrip> trip = timetable.trip(ids.get(j));
      if (trip.isPresent()
          && timetable
              .departureOnServiceDay(trip.get(), vacancy.key().serviceDate())
              .plus(current.assignTolerance())
              .isAfter(now)) {
        return true;
      }
    }
    return false;
  }

  /**
   * 替补车最早能接交路里的哪一班：从 {@code fromIndex} 起第一班有出库线路能把车<b>准点</b>送到它起点的。
   *
   * <p>起点本身就是车库（首站 CRET）的班次不在这里派：那一班自己的票就会从车库出车，交路空着时出车即绑上。 出库线路取表里终点在那一班起点站台组的 CREATE
   * 线路或已证实可以重走的原交路首班（见 {@link DutyRelief}），出库时刻 = 计划发车 − 走行 − 就绪；这个时刻已经过去（超出 {@link
   * #REPLACEMENT_ISSUE_GRACE}）就换下一条候选：原定线路赶不上准点、走行最短的本线线路赶得上时用后者，两条都赶不上才跳过这一班，
   * 不在发车容差内晚点接：晚到的替补会和同线路的下一班挤在一起开，接着又被晚点上限换下、连带取消后面的班次。没有出库线路或来不及准点时试下一班。
   *
   * @return 替补计划；一班都接不上时为空
   */
  private Optional<Replacement> replacementFor(
      DutyKey key, int fromIndex, Instant now, Settings current) {
    Snapshot active = snapshot;
    Timetable timetable = active.byId().get(key.timetableId());
    if (timetable == null) {
      return Optional.empty();
    }
    Optional<VehicleDuty> dutyOpt = timetable.duty(key.dutyId());
    if (dutyOpt.isEmpty()) {
      return Optional.empty();
    }
    VehicleDuty duty = dutyOpt.get();
    DutyRelief relief = active.relief().get(timetable.id());
    List<UUID> ids = duty.tripIds();
    for (int j = Math.max(0, fromIndex); j < ids.size(); j++) {
      Optional<TimetableTrip> tripOpt = timetable.trip(ids.get(j));
      if (tripOpt.isEmpty()) {
        continue;
      }
      TimetableTrip trip = tripOpt.get();
      DueTrip due = dueTrip(timetable, trip, key);
      Instant departure = due.departure();
      for (TimetableRoutePlan create : replacementRoutes(relief, duty, j, due)) {
        long lead = relief.leadSeconds(create);
        Instant issueAt = departure.minusSeconds(lead);
        // 最晚出库：计划出库时刻再宽限几秒（出票检查的间隔），晚过这一刻出库就赶不上准点。
        Instant latestIssue = issueAt.plus(replacementGrace(issueAt, now));
        if (latestIssue.isBefore(now)) {
          continue;
        }
        return Optional.of(
            new Replacement(
                timetable, duty, key, j, trip, create.routeId(), issueAt, latestIssue, departure));
      }
    }
    return Optional.empty();
  }

  /** 初次出票和繁忙后重试都核对同一班的归属、取消记录和当前 CRET 证据。 */
  private List<TimetableRoutePlan> replacementRoutes(
      DutyRelief relief, VehicleDuty duty, int index, DueTrip due) {
    Timetable table = due.timetable();
    var target = table.tripPlan(due.trip());
    if (target.isEmpty()
        || startsAtDepot(target.get())
        || !notCancelled(due)
        || matcher.claimed(table.id(), due.trip().id(), due.serviceDate())) {
      return List.of();
    }
    return relief.routes(
        table, duty, index, target.get(), plan -> startsWithCret(plan).orElse(false));
  }

  /** 只复核已出票的目标和出库线路，不能让旧票跳到其他班次或改用另一条线路。 重试队列负责时限，若此票失效则由下一轮正常补车流程重新择班。 */
  public boolean canRetryReplacement(TicketIntent intent, UUID routeId) {
    if (intent == null
        || intent.kind() != RouteOperationType.CREATE
        || !ledger.awaitsReplacement(intent)) {
      return false;
    }
    Snapshot active = snapshot;
    var target = tripOfIntent(active, intent);
    if (target.isEmpty()) {
      return false;
    }
    Timetable table = target.get().timetable();
    var duty = table.duty(intent.dutyId()).orElseThrow();
    return replacementRoutes(
            active.relief().get(table.id()), duty, intent.tripIndex(), target.get())
        .stream()
        .anyMatch(route -> route.routeId().equals(routeId));
  }

  /**
   * 只有计划出库时刻落在两次检查之间，才按实际检查间隔补偿，最多 {@link #REPLACEMENT_CHECK_GAP_LIMIT}。 上轮已到点的班次继续使用 {@link
   * #REPLACEMENT_ISSUE_GRACE}，避免卡顿后给已过期的重试票重新出票。
   */
  private Duration replacementGrace(Instant issueAt, Instant now) {
    Instant last = lastReplacementCheck;
    if (last == null || !issueAt.isAfter(last) || issueAt.isAfter(now)) {
      return REPLACEMENT_ISSUE_GRACE;
    }
    Duration gap = Duration.between(last, now);
    if (gap.compareTo(REPLACEMENT_CHECK_GAP_LIMIT) > 0) {
      gap = REPLACEMENT_CHECK_GAP_LIMIT;
    }
    return gap.compareTo(REPLACEMENT_ISSUE_GRACE) > 0 ? gap : REPLACEMENT_ISSUE_GRACE;
  }

  /**
   * 这条线路是不是从车库出发（出库线路，或首站 CRET 的运营线路）：它的票自己会出车，不用替补去接。
   *
   * <p>不按起点节点名判断：车库股道上的折返点也写成 {@code :D:}，从那里发车的班次要靠前一班的车或替补来接。查不到交路时先按车库出发保护，避免误派替补或取消。
   *
   * @param plan 线路档案
   * @return 从车库出发返回 true
   */
  public boolean startsAtDepot(TimetableRoutePlan plan) {
    if (plan.startsAtDepot()) {
      return true;
    }
    return startsWithCret(plan).orElse(true);
  }

  private Optional<Boolean> startsWithCret(TimetableRoutePlan plan) {
    try {
      return cretLookup.apply(plan.baseRouteId());
    } catch (RuntimeException ex) {
      return Optional.empty();
    }
  }

  /**
   * 这张续班票（或回库票）是不是在等它自己交路的车：车还绑在交路上，也还没跑过这一班。
   *
   * <p>等的期间票不按"计划时刻 + 容差"作废，晚点就晚发。作废的话车到终点就没有班可接；终点没有回库线路时（原地折返的车站），
   * 它只能占着站台，后车全都进不来。等待仍有上界：车被换下（{@link DutyLedger#vacate}）或离开运行时管辖，交路就不再归它，票照常到期；
   * 出票侧另有折返票的最长等待（{@code spawn.pending-layover-max-age-seconds}）。
   *
   * @param intent 票据的交路意图
   * @return 本交路的车还在路上时为 true；未由时刻表出票、出库类票、交路没有车时为 false
   */
  public boolean awaitsOwnVehicle(TicketIntent intent) {
    Settings current = settings;
    if (!current.enabled() || !current.spawnEnabled() || intent == null) {
      return false;
    }
    boolean returnLeg = intent.kind() == RouteOperationType.RETURN;
    boolean continuation =
        returnLeg || (intent.kind() == RouteOperationType.OPERATION && intent.tripIndex() > 0);
    if (!continuation) {
      return splitChildAwaitsVehicle(intent);
    }
    Optional<String> holder = ledger.holderOf(intent.key());
    if (holder.isEmpty()) {
      return false;
    }
    Optional<DutyProgress> progress = ledger.progressOf(holder.get());
    if (progress.isEmpty()) {
      // 出库票派出后、首班绑定前还没有进度：车在出库走行上，同样是在路上。
      return true;
    }
    if (!progress.get().dutyId().equals(intent.dutyId())) {
      return false;
    }
    if (!returnLeg) {
      return progress.get().assignedTrips() <= intent.tripIndex();
    }
    // 车已经跑上了回库班（例如被回收沿交路自己的回库线路派走）：这张回库票不再等它。
    return returnTripOf(intent.key())
        .filter(due -> due.trip().id().equals(progress.get().lastTripId()))
        .isEmpty();
  }

  /** 由拆分开始的交路的首班：车已经解下在等，或主干那辆车还没跑过拆分的那一班，票就等它（与续班同一条：晚点就晚发）。 主干拆不开、主干没车或已经跑过去了就不等，票照常到期。 */
  private boolean splitChildAwaitsVehicle(TicketIntent intent) {
    if (intent.kind() != RouteOperationType.OPERATION
        || intent.tripIndex() != 0
        || splitVehicles.failed(intent.key())) {
      return false;
    }
    if (splitVehicles.waiting(intent.key())) {
      return true;
    }
    Timetable timetable = snapshot.byId().get(intent.timetableId());
    Optional<UUID> parentTrip =
        timetable == null
            ? Optional.empty()
            : timetable.duty(intent.dutyId()).flatMap(duty -> duty.coupling().splitFromTripId());
    if (parentTrip.isEmpty()) {
      return false;
    }
    for (VehicleDuty parent : timetable.duties()) {
      int position = parent.tripIds().indexOf(parentTrip.get());
      if (position < 0) {
        continue;
      }
      DutyKey parentKey = new DutyKey(intent.timetableId(), parent.id(), intent.serviceDate());
      return ledger
          .holderOf(parentKey)
          .flatMap(ledger::progressOf)
          .filter(progress -> progress.dutyId().equals(parent.id()))
          .map(progress -> progress.assignedTrips() <= position + 1)
          .orElse(false);
    }
    return false;
  }

  /**
   * 联挂缺车：主干交路首班要在中途挂上回程支线的车，而那条回程支线交路此刻没有着落的车（没绑上车、没有解下待接的车、生出它的主干车也不会再拆出来）。
   * 回程支线的车只能从解编里来，链条一断（中途开始按表、某一班拆不开）就接不上了：这时主干出车就出整列，到联挂站不等，照样能在后面的解编站拆开，
   * 拆出的车接上支线，下一圈的回程支线就有车了。只读。
   *
   * @param duty 主干交路
   * @return 首班不联挂、或回程支线的车有着落时为 false
   */
  public boolean feederMissing(DutyKey duty) {
    Timetable timetable = duty == null ? null : snapshot.byId().get(duty.timetableId());
    Optional<VehicleDuty> trunk =
        timetable == null ? Optional.empty() : timetable.duty(duty.dutyId());
    if (trunk.isEmpty() || trunk.get().tripIds().isEmpty()) {
      return false;
    }
    UUID first = trunk.get().tripIds().get(0);
    for (VehicleDuty feeder : timetable.duties()) {
      if (feeder.coupling().joinsTripId().filter(first::equals).isPresent()) {
        DutyKey key = new DutyKey(duty.timetableId(), feeder.id(), duty.serviceDate());
        return ledger.holderOf(key).isEmpty()
            && !splitChildAwaitsVehicle(
                new TicketIntent(
                    key.timetableId(),
                    key.dutyId(),
                    key.serviceDate(),
                    RouteOperationType.OPERATION,
                    0));
      }
    }
    return false;
  }

  /** 交路由拆分开始。 */
  private boolean splitStarted(DutyKey key) {
    Timetable timetable = snapshot.byId().get(key.timetableId());
    return timetable != null
        && timetable.duty(key.dutyId()).map(duty -> duty.coupling().startsBySplit()).orElse(false);
  }

  /**
   * 解编：车在本站要解下的那一段在表上对应哪条子交路（主干车正在跑的这一班生出的那条）。
   *
   * @param trainName 主干车
   * @return 车没绑交路时为 {@link SplitPlan#UNBOUND}（按无表处理）；绑了交路、表上这一班不拆时为 {@link SplitPlan#NONE}
   */
  public SplitPlan splitPlanOf(String trainName) {
    String key = keyOf(trainName);
    if (!settings.enabled() || key == null) {
      return SplitPlan.UNBOUND;
    }
    Optional<DutyKey> bound = ledger.bindingOf(key);
    if (bound.isEmpty()) {
      return SplitPlan.UNBOUND;
    }
    Timetable timetable = snapshot.byId().get(bound.get().timetableId());
    Optional<DutyProgress> progress = ledger.progressOf(key);
    if (timetable == null || progress.isEmpty()) {
      return SplitPlan.NONE;
    }
    return splitOfTrip(timetable, progress.get().lastTripId(), bound.get().serviceDate());
  }

  /**
   * 这辆车接下来那一趟（{@link #nextDepartureOf}）在表上拆不拆：停在终点等下一趟的车，站牌按下一趟提前写分行。只读。
   *
   * @param trainName 列车名
   * @return 查不到下一趟时为 {@link SplitPlan#UNBOUND}；那一趟不拆时为 {@link SplitPlan#NONE}
   */
  public SplitPlan splitPlanOfNext(String trainName) {
    Optional<DueTrip> next = nextDepartureOf(trainName);
    if (next.isEmpty()) {
      return SplitPlan.UNBOUND;
    }
    Timetable timetable = next.get().timetable();
    UUID tripId = next.get().trip().id();
    String key = keyOf(trainName);
    LocalDate date =
        Optional.ofNullable(key)
            .flatMap(ledger::bindingOf)
            .map(DutyKey::serviceDate)
            .orElse(next.get().serviceDate());
    return splitOfTrip(timetable, tripId, date);
  }

  /**
   * 表上还没出车的一班（站牌上的预测与待发行）拆不拆：站牌按表提前写分行。只看载客班次；只读。
   *
   * @param intent 那一班的票据意图
   * @return 那一班跑哪条交路、拆不拆；查不到表、交路或班次时为空
   */
  public Optional<PlannedTrip> plannedTripOf(TicketIntent intent) {
    if (intent == null || intent.kind() != RouteOperationType.OPERATION) {
      return Optional.empty();
    }
    Timetable timetable = snapshot.byId().get(intent.timetableId());
    Optional<VehicleDuty> duty =
        timetable == null ? Optional.empty() : timetable.duty(intent.dutyId());
    if (duty.isEmpty() || intent.tripIndex() >= duty.get().tripIds().size()) {
      return Optional.empty();
    }
    UUID tripId = duty.get().tripIds().get(intent.tripIndex());
    return timetable
        .trip(tripId)
        .map(
            trip ->
                new PlannedTrip(
                    trip.routeId(), splitOfTrip(timetable, tripId, intent.serviceDate())));
  }

  /**
   * 表上还没出车的一班在联挂里是哪一方：站牌按表提前写联挂页与“本站联挂”。主干是被并进来的那一班；回程支线是以联挂结束的交路的末班。只读，任意线程可调。
   *
   * @param intent 那一班的票据意图
   * @return 不联挂、查不到表或班次时为空
   */
  public Optional<PlannedJoin> plannedJoinOf(TicketIntent intent) {
    if (intent == null || intent.kind() != RouteOperationType.OPERATION) {
      return Optional.empty();
    }
    Timetable timetable = snapshot.byId().get(intent.timetableId());
    Optional<VehicleDuty> duty =
        timetable == null ? Optional.empty() : timetable.duty(intent.dutyId());
    if (duty.isEmpty() || intent.tripIndex() >= duty.get().tripIds().size()) {
      return Optional.empty();
    }
    UUID tripId = duty.get().tripIds().get(intent.tripIndex());
    Optional<TimetableTrip> trip = timetable.trip(tripId);
    if (trip.isEmpty()) {
      return Optional.empty();
    }
    // 回程支线：以联挂结束的交路，末班开到联挂站并进主干那一班
    boolean last = intent.tripIndex() == duty.get().tripIds().size() - 1;
    Optional<UUID> joins = duty.get().coupling().joinsTripId().filter(id -> last);
    if (joins.isPresent()) {
      Optional<TimetableTrip> trunk = timetable.trip(joins.get());
      return trunk.map(
          found ->
              new PlannedJoin(
                  trip.get().routeId(),
                  found.routeId(),
                  trip.get().routeId(),
                  false,
                  found.dutyId().flatMap(timetable::duty).flatMap(VehicleDuty::consist),
                  duty.get().consist()));
    }
    // 主干：表上有回程支线并进这一班
    for (VehicleDuty feeder : timetable.duties()) {
      if (feeder.coupling().joinsTripId().filter(tripId::equals).isEmpty()
          || feeder.tripIds().isEmpty()) {
        continue;
      }
      UUID feederTrip = feeder.tripIds().get(feeder.tripIds().size() - 1);
      return timetable
          .trip(feederTrip)
          .map(
              found ->
                  new PlannedJoin(
                      trip.get().routeId(),
                      trip.get().routeId(),
                      found.routeId(),
                      true,
                      duty.get().consist(),
                      feeder.consist()));
    }
    return Optional.empty();
  }

  /** 表上第 {@code tripId} 班生出的子交路；没有时为 {@link SplitPlan#NONE}。 */
  private static SplitPlan splitOfTrip(Timetable timetable, UUID tripId, LocalDate serviceDate) {
    for (VehicleDuty duty : timetable.duties()) {
      if (duty.coupling().splitFromTripId().filter(tripId::equals).isPresent()) {
        return new SplitPlan(
            true,
            Optional.of(new DutyKey(timetable.id(), duty.id(), serviceDate)),
            duty.tripIds().isEmpty());
      }
    }
    return SplitPlan.NONE;
  }

  /**
   * 解下的车接子交路：有班次的子交路由首班票接它（首班只接它、它只接子交路的票）；只回库的子交路直接绑上，回库票带它走。
   *
   * @param child 子交路
   * @param trainName 解下的车
   * @param tripless 子交路没有班次（只回库）
   */
  public void pinSplit(DutyKey child, String trainName, boolean tripless) {
    String key = keyOf(trainName);
    if (child == null || key == null) {
      return;
    }
    if (tripless) {
      bindDuty(trainName, child, "split");
      return;
    }
    splitVehicles.pin(child, key);
    debugLogger.accept("TIMETABLE_SPLIT_PINNED train=" + trainName + " duty=" + child.describe());
  }

  /**
   * 联挂：主干车在本站要挂上的回程支线车（表上主干正在跑的这一班由哪条交路的车并进来）。
   *
   * @param trainName 主干车
   * @return 车没绑交路时为 {@link JoinPlan#UNBOUND}（按无表处理）；绑了交路、表上这一班不挂时为 {@link JoinPlan#NONE}
   */
  public JoinPlan joinPlanOf(String trainName) {
    String key = keyOf(trainName);
    if (!settings.enabled() || key == null) {
      return JoinPlan.UNBOUND;
    }
    Optional<DutyKey> bound = ledger.bindingOf(key);
    if (bound.isEmpty()) {
      return JoinPlan.UNBOUND;
    }
    Timetable timetable = snapshot.byId().get(bound.get().timetableId());
    Optional<DutyProgress> progress = ledger.progressOf(key);
    if (timetable == null || progress.isEmpty()) {
      return JoinPlan.NONE;
    }
    UUID running = progress.get().lastTripId();
    for (VehicleDuty duty : timetable.duties()) {
      if (duty.coupling().joinsTripId().filter(running::equals).isPresent()) {
        DutyKey feeder = new DutyKey(timetable.id(), duty.id(), bound.get().serviceDate());
        return new JoinPlan(
            true, Optional.of(feeder), ledger.holderOf(feeder).map(ledger::displayName));
      }
    }
    return JoinPlan.NONE;
  }

  /**
   * 以联挂结束的交路的车跑完、在联挂站等主干：它要并进的那一班主干还会不会来。
   *
   * <p>那一班没取消，且主干交路的车还没跑过那一班；主干交路还没出车时，首班没误点作废（没过发车容差，或票还在等车）就算会来。
   *
   * @param trainName 回程支线车
   * @return 车的交路不以联挂结束时为空
   */
  public Optional<JoinTrunk> joinTrunkOf(String trainName) {
    String key = keyOf(trainName);
    if (!settings.enabled() || key == null) {
      return Optional.empty();
    }
    Optional<DutyKey> bound = ledger.bindingOf(key);
    Timetable timetable = bound.map(b -> snapshot.byId().get(b.timetableId())).orElse(null);
    if (timetable == null) {
      return Optional.empty();
    }
    Optional<UUID> trunkTrip =
        timetable.duty(bound.get().dutyId()).flatMap(duty -> duty.coupling().joinsTripId());
    if (trunkTrip.isEmpty()) {
      return Optional.empty();
    }
    if (cancellations
        .find(timetable.id(), trunkTrip.get(), bound.get().serviceDate())
        .isPresent()) {
      return Optional.of(JoinTrunk.NOT_COMING);
    }
    for (VehicleDuty trunk : timetable.duties()) {
      int position = trunk.tripIds().indexOf(trunkTrip.get());
      if (position < 0) {
        continue;
      }
      DutyKey trunkKey = new DutyKey(timetable.id(), trunk.id(), bound.get().serviceDate());
      Optional<String> holder = ledger.holderOf(trunkKey);
      if (holder.isEmpty()) {
        BoundDuty pending = new BoundDuty(trunkKey, timetable, trunk.tripIds());
        boolean missed =
            pending.trip(0).filter(first -> overdue(pending, first, settings)).isPresent()
                && !ticketWaiting(pending, 0);
        return Optional.of(
            missed
                ? JoinTrunk.NOT_COMING
                : new JoinTrunk(true, Optional.empty(), Optional.of(trunkKey), position));
      }
      boolean coming =
          holder
              .flatMap(ledger::progressOf)
              .filter(p -> p.dutyId().equals(trunk.id()))
              .map(p -> p.assignedTrips() <= position + 1)
              .orElse(false);
      return Optional.of(
          coming
              ? new JoinTrunk(
                  true, holder.map(ledger::displayName), Optional.of(trunkKey), position)
              : JoinTrunk.NOT_COMING);
    }
    return Optional.of(JoinTrunk.NOT_COMING);
  }

  /** 解下的车被派走或不再等子交路：作废它的解编对应。 */
  public void unpinSplit(String trainName) {
    String key = keyOf(trainName);
    if (key != null) {
      splitVehicles.release(key);
    }
  }

  /** 交路首班（没取消）；查不到表、交路，交路没有班次或首班已取消时为空。 */
  public Optional<DueTrip> firstTripOf(DutyKey duty) {
    Timetable timetable = duty == null ? null : snapshot.byId().get(duty.timetableId());
    if (timetable == null) {
      return Optional.empty();
    }
    return timetable
        .duty(duty.dutyId())
        .filter(found -> !found.tripIds().isEmpty())
        .flatMap(found -> timetable.trip(found.tripIds().get(0)))
        .map(trip -> dueTrip(timetable, trip, duty))
        .filter(this::notCancelled);
  }

  /** 交路首班的线路；查不到表、交路，或交路没有班次时为空。 */
  public Optional<UUID> firstRouteOf(DutyKey duty) {
    if (duty == null) {
      return Optional.empty();
    }
    Timetable timetable = snapshot.byId().get(duty.timetableId());
    if (timetable == null) {
      return Optional.empty();
    }
    return timetable
        .duty(duty.dutyId())
        .filter(found -> !found.tripIds().isEmpty())
        .flatMap(found -> timetable.trip(found.tripIds().get(0)))
        .map(TimetableTrip::routeId);
  }

  /** 主干拆不开：子交路落空，首班不接任何车，票到期照常登记取消。 */
  public void splitFailed(DutyKey child) {
    if (child != null) {
      splitVehicles.fail(child);
    }
  }

  /**
   * 交路的下一班（进度之后的第一班）是否已经接不上：过了发车容差，它的票也不在了；查不到归属、表、交路或下一班时返回 false。
   *
   * <p>票还在等这辆车时不算接不上：晚点就晚发（{@link #awaitsOwnVehicle}）。换车（{@link #replacementsDue}）同样以此为准—— 只看时刻的话，
   * 换下原车会让这一班的票立即作废，而原车本来会晚点把它跑掉。
   */
  private boolean nextTripMissed(String key, DutyProgress progress, Settings current) {
    int next = progress.assignedTrips();
    return boundDuty(key, progress)
        .filter(
            duty ->
                duty.trip(next).filter(trip -> overdue(duty, trip, current)).isPresent()
                    && !ticketWaiting(duty, next))
        .isPresent();
  }

  /**
   * 交路剩下的班次是否都已接不上：末班过了发车容差，剩下的班次也没有一张票还在等这辆车。
   *
   * <p>末班过了容差，前面的只会更早；但续班票等本交路的车时不会到期（{@link #awaitsOwnVehicle}），所以还要看票。 查不到归属、表、交路或末班时返回
   * false，保持"交路没跑完不准回库"的原判定。
   */
  private boolean continuationLost(String key, DutyProgress progress, Settings current) {
    Optional<BoundDuty> bound = boundDuty(key, progress);
    if (bound.isEmpty()) {
      return false;
    }
    BoundDuty duty = bound.get();
    int last = duty.tripIds().size() - 1;
    if (duty.trip(last).filter(trip -> overdue(duty, trip, current)).isEmpty()) {
      return false;
    }
    for (int index = progress.assignedTrips(); index <= last; index++) {
      if (ticketWaiting(duty, index)) {
        return false;
      }
    }
    return true;
  }

  /**
   * 车所绑的交路。
   *
   * @param key 交路身份
   * @param timetable 所属时刻表
   * @param tripIds 交路里的班次，按执行顺序
   */
  private record BoundDuty(DutyKey key, Timetable timetable, List<UUID> tripIds) {

    /** 交路里第 {@code index} 班（0 起）；越界时为空。 */
    Optional<TimetableTrip> trip(int index) {
      return index >= 0 && index < tripIds.size()
          ? timetable.trip(tripIds.get(index))
          : Optional.empty();
    }
  }

  /**
   * 中途替补尚未接班时，进度指向第一个未接班次，保存的车次 ID 也正是该班的占位； 正常派发后进度越过该班，两者不再相等。恢复无展示行的出库走行也使用同一种表示。
   * 只按下标查交路，避免替补在每站重复扫描全表，或把原车的取消记录撤销。
   */
  private boolean isReliefRun(String key) {
    var progress = ledger.progressOf(key).orElse(null);
    if (progress == null || progress.assignedTrips() <= 0 || progress.exhausted()) {
      return false;
    }
    return boundDuty(key, progress)
        .flatMap(duty -> duty.trip(progress.assignedTrips()))
        .filter(trip -> trip.id().equals(progress.lastTripId()))
        .isPresent();
  }

  /** 这辆车所绑、与进度同一个的交路；查不到归属、表或交路时为空。 */
  private Optional<BoundDuty> boundDuty(String key, DutyProgress progress) {
    return ledger
        .bindingOf(key)
        .filter(bound -> bound.dutyId().equals(progress.dutyId()))
        .flatMap(
            bound ->
                Optional.ofNullable(snapshot.byId().get(bound.timetableId()))
                    .flatMap(
                        timetable ->
                            timetable
                                .duty(progress.dutyId())
                                .map(duty -> new BoundDuty(bound, timetable, duty.tripIds()))));
  }

  /** 这一班的计划发车加上容差已经过去（表定票按这个时刻到期）。 */
  private boolean overdue(BoundDuty duty, TimetableTrip trip, Settings current) {
    return duty.timetable()
        .departureOnServiceDay(trip, duty.key().serviceDate())
        .plus(current.assignTolerance())
        .isBefore(clock.get());
  }

  /** 出票侧还有交路第 {@code index} 班的票在等车。 */
  private boolean ticketWaiting(BoundDuty duty, int index) {
    DutyKey key = duty.key();
    return pendingTicket.test(
        new TicketIntent(
            key.timetableId(),
            key.dutyId(),
            key.serviceDate(),
            RouteOperationType.OPERATION,
            index));
  }

  /**
   * 这辆待命车能不能接这张票。
   *
   * <p>票据认识 duty 之后，"接班"才有了硬定义：一个 duty 的第 N+1 班只能由跑完第 N 班的那辆车来接。 否则一张票会抓走终点上任何一辆顺手的车，
   * 把别的交路的车拐跑，那条交路后面的班次就开了天窗——而时刻表侧看不出原因。
   *
   * <ul>
   *   <li>车已经绑在某个交路上：只接同一交路的票。
   *   <li>车没绑交路（自由运行）：只能接交路的首班——出库票实体化的车在派发回调里就已绑定，所以首班通常接的也是本交路的车；
   *       续班要等的是本交路那辆车，晚点就晚点跑；回库票同样只带本交路的车，自由运行的车交给 ReclaimManager 的闲置回收。
   * </ul>
   *
   * @param intent 票据的交路意图
   * @param trainName 候选列车
   * @return 允许返回 true；未启用按表运行时恒为 true
   */
  public boolean acceptsVehicle(TicketIntent intent, String trainName) {
    Settings current = settings;
    if (!current.enabled() || intent == null) {
      return true;
    }
    String key = keyOf(trainName);
    if (key == null) {
      return true;
    }
    boolean splitStarted = splitStarted(intent.key());
    // 主干还会来、车还没解下来：首班留给它（已经绑上这条交路的车不受限）
    boolean trunkComing =
        splitStarted
            && ledger.bindingOf(key).filter(intent.key()::equals).isEmpty()
            && splitChildAwaitsVehicle(intent);
    if (!splitVehicles.accepts(intent, key, trainName, splitStarted, trunkComing)) {
      return false;
    }
    if (!ledger.acceptsVehicle(intent, key, trainName)) {
      return false;
    }
    // 同一交路可能还挂着被跳过的旧票或后续回库票。替补不能被抢去跑别的班。
    if (isReliefRun(key)) {
      return intent.kind() == RouteOperationType.OPERATION
          && ledger
              .progressOf(key)
              .filter(progress -> progress.assignedTrips() == intent.tripIndex())
              .isPresent();
    }
    // 已绑交路的车 ledger 只放它自己交路的票；没绑交路的车接首班时车型还得对上。
    return ledger.bindingOf(key).isPresent() || consistAccepts(intent, trainName);
  }

  /**
   * 没绑交路的车接交路的首班：交路带车型时车型须相同；读不出车型的车不接带车型的交路（宁可少绑）。
   *
   * @return 交路不带车型、或车型相同时为 true
   */
  private boolean consistAccepts(TicketIntent intent, String trainName) {
    Timetable timetable = snapshot.byId().get(intent.key().timetableId());
    Optional<String> required =
        timetable == null
            ? Optional.empty()
            : timetable.duty(intent.key().dutyId()).flatMap(VehicleDuty::consist);
    if (required.isEmpty()) {
      return true;
    }
    Optional<String> actual = consistOfVehicle(trainName);
    if (org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistKey.same(required, actual)) {
      return true;
    }
    debugLogger.accept(
        "TIMETABLE_CANDIDATE_REJECT train="
            + trainName
            + " ticketDuty="
            + intent.key().describe()
            + " dutyConsist="
            + required.get()
            + " trainConsist="
            + actual.orElse("-")
            + " reason=consist-mismatch");
    return false;
  }

  /** 列车的车型（出车时写的编组标签，归一后的键）；读不出时为空。 */
  private Optional<String> consistOfVehicle(String trainName) {
    try {
      Optional<String> consist = consistOfTrain.apply(trainName);
      return consist == null ? Optional.empty() : consist;
    } catch (RuntimeException ex) {
      return Optional.empty();
    }
  }

  /**
   * 接入列车车型的读取（列车名 → 车上编组标签归一后的键）。未接入时一律读不出，带车型的交路只由出库票实体化的车跑。
   *
   * @param reader 读取函数；null 恢复默认
   */
  public void setConsistOfTrain(Function<String, Optional<String>> reader) {
    this.consistOfTrain = reader == null ? name -> Optional.empty() : reader;
  }

  /**
   * 接入“不按表跑的列车”判定（叫来的车）：这些车在车站不匹配车次、不绑交路、不按表扣车。
   *
   * @param predicate 列车名 → 是否不按表跑；null 恢复默认（都按表）
   */
  public void setUnscheduledTrain(java.util.function.Predicate<String> predicate) {
    this.unscheduledTrain = predicate == null ? name -> false : predicate;
  }

  /**
   * 接入"交路首站是不是 CRET"的查询，与发车侧是否从车库出车同一个依据。
   *
   * @param predicate 交路 ID → 首站带 CRET；查不到交路时应返回 true（按车库起点处理，不派替补、不取消）；null 恢复默认（都不是）
   */
  public void setRouteStartsWithCret(Predicate<UUID> predicate) {
    // 旧接口用 true 同时表示“是”和“未知”，只能作为禁止补车的依据。
    setCretLookup(
        id -> predicate != null && predicate.test(id) ? Optional.empty() : Optional.of(false));
  }

  /** 仅明确的首站 CRET 能证明运营线路可用作出库走行。未知状态阻止补车和取消。 */
  public void setCretLookup(Function<UUID, Optional<Boolean>> lookup) {
    this.cretLookup = java.util.Objects.requireNonNull(lookup);
  }

  private boolean unscheduled(String trainName) {
    try {
      return trainName != null && unscheduledTrain.test(trainName);
    } catch (RuntimeException ex) {
      return false;
    }
  }

  /**
   * 把一辆车绑到某个交路上。
   *
   * <p>两个入口：出库票实体化了一辆车（发车侧回调）；列车在门控上首次绑定到带 duty 的车次。 已经绑在别的交路上时不覆盖——那是一辆被错派的车，覆盖只会把错误藏起来。
   */
  public void bindDuty(String trainName, DutyKey duty, String reason) {
    if (!settings.enabled() || duty == null) {
      return;
    }
    String key = keyOf(trainName);
    if (key != null) {
      ledger.bind(trainName, key, duty, reason);
      // 解下的车绑上了交路：由交路绑定接手，不再按解编对应挑票
      splitVehicles.release(key);
    }
  }

  /**
   * 这张票要从车库新出一辆车、而它的交路已经有车在跑时，返回那辆车。
   *
   * <p>同一交路只能有一辆车。重启后留在线上的车没有交路归属，它在门控上按时间绑到当前那一班，也就接下了那一班的交路；
   * 这时那一班的出库票再出库，就是同一交路两辆车——后出的那辆只能去抢下一班，从此每辆车错一班。
   *
   * <p>只管"会新出一辆车"的票：出库走行票，以及交路没有出库走行、首班本身从车库始发时的首班票。 续班与回库票只接本交路的车，本来就不会多出车。
   *
   * @param intent 票据的交路意图
   * @return 已经在跑这个交路的车（规范化后的键）；未启用按表运行、不是出库类票、或交路还没有车时为空
   */
  public Optional<String> runningVehicleFor(TicketIntent intent) {
    if (!settings.enabled() || intent == null || !materializesVehicle(intent)) {
      return Optional.empty();
    }
    return ledger.holderOf(intent.key());
  }

  /** 出库走行和自带出库的首班需要预留出车名额，续班与回库复用既有车辆。 */
  public boolean materializesVehicle(TicketIntent intent) {
    if (intent.kind() == RouteOperationType.CREATE) {
      return true;
    }
    if (intent.kind() != RouteOperationType.OPERATION || intent.tripIndex() != 0) {
      return false;
    }
    return Optional.ofNullable(snapshot.byId().get(intent.timetableId()))
        .flatMap(timetable -> timetable.duty(intent.dutyId()))
        .map(duty -> duty.createRouteId().isEmpty())
        .orElse(false);
  }

  /** 查询某辆车绑在哪个交路上。 */
  public Optional<DutyKey> dutyBindingOf(String trainName) {
    return ledger.bindingOf(keyOf(trainName));
  }

  /**
   * 促成绑定的那次到站最早可以早于绑定多久。
   *
   * <p>车次在发车门控时才绑定，而这一站的到站发生在停站与按表等点（上限 150 秒）之前。 更早的记录属于上一趟车，不能拿来算本车次的偏差。
   */
  private static final Duration BIND_ARRIVAL_LOOKBACK = Duration.ofMinutes(10);

  /**
   * 与公开车次查询同口径的实际到发。偏差相对于原始计划时刻，保留提前量，不套用运营账本的到站停稳修正。 缺少计划时仍可展示最近停靠点。版本取自同一条事件，避免到发当拍把旧偏差和新版本拼在一起。
   */
  public record ActualStop(
      UUID tripId, StationPresenceTracker.StopRecord stop, OptionalLong delaySeconds) {
    /** 同一站到、发偏差即使相同也要分别结算，重复读取同一事件则保留本段余额。 */
    public String stamp() {
      return tripId
          + "#"
          + stop.stopIndex()
          + (stop.arrival() ? "A" : "D")
          + stop.at().toEpochMilli();
    }
  }

  /** 直接读本车最近一次实际到发，不构造含 ETA 的车次视图。终点站运营账本结账后仍可供驾驶结算。 */
  public Optional<ActualStop> lastActualStop(
      TimetableAssignment a, StationPresenceTracker tracker) {
    return tracker
        .lastStop(a.trainName())
        .filter(stop -> belongsToTrip(stop, a))
        .map(
            stop -> {
              Optional<Instant> planned = plannedTime(a, stop.stopIndex(), stop.arrival());
              OptionalLong delay =
                  planned.isPresent()
                      ? OptionalLong.of(Duration.between(planned.get(), stop.at()).getSeconds())
                      : OptionalLong.empty();
              return new ActualStop(a.tripId(), stop, delay);
            });
  }

  /** 到发记录是否属于这个车次：同一交路，且发生在绑定之后，或正是促成绑定的那次到站。 */
  private static boolean belongsToTrip(
      StationPresenceTracker.StopRecord record, TimetableAssignment a) {
    if (record.routeUuid().filter(a.routeId()::equals).isEmpty()) {
      return false;
    }
    if (!record.at().isBefore(a.assignedAt())) {
      return true;
    }
    return record.arrival()
        && record.stopIndex() == a.assignedAtStopIndex()
        && !record.at().isBefore(a.assignedAt().minus(BIND_ARRIVAL_LOOKBACK));
  }

  /** 查询某辆车当前的车次绑定。 */
  public Optional<TimetableAssignment> assignmentOf(String trainName) {
    return matcher.get(keyOf(trainName));
  }

  /**
   * 只读查询：已绑定车次的列车在某个停靠点的计划发车时刻。
   *
   * <p>与 {@link #scheduledDepartureAt} 不同：不建立、不解除绑定，也不写日志——ETA 与公开 API 可以放心轮询。
   * 未启用按表运行、或列车尚未绑定车次时为空。
   *
   * @param trainName 列车名（大小写不敏感）
   * @param stopIndex 停靠序号（与运行时进度索引同义）
   * @return 计划发车时刻
   */
  public Optional<Instant> plannedDepartureOf(String trainName, int stopIndex) {
    if (!settings.enabled()) {
      return Optional.empty();
    }
    return assignmentOf(trainName).flatMap(assignment -> plannedTime(assignment, stopIndex, false));
  }

  /** 按给定绑定读取原始表定时刻。一次到发采样中不再查第二次车次绑定。 */
  private Optional<Instant> plannedTime(
      TimetableAssignment assignment, int stopIndex, boolean arrival) {
    return resolveTimetable(assignment)
        .flatMap(
            table ->
                table
                    .tripByCode(assignment.tripCode())
                    .flatMap(
                        trip ->
                            arrival
                                ? table.scheduledArrival(trip, stopIndex, assignment.serviceDate())
                                : table.scheduledDeparture(
                                    trip, stopIndex, assignment.serviceDate())));
  }

  /**
   * 只读查询：已绑定车次的列车在某个停靠点的计划到达时刻。语义同 {@link #plannedDepartureOf}。
   *
   * @param trainName 列车名（大小写不敏感）
   * @param stopIndex 停靠序号
   * @return 计划到达时刻
   */
  public Optional<Instant> plannedArrivalOf(String trainName, int stopIndex) {
    if (!settings.enabled()) {
      return Optional.empty();
    }
    return assignmentOf(trainName).flatMap(assignment -> plannedTime(assignment, stopIndex, true));
  }

  /**
   * {@inheritDoc}
   *
   * <p>只认当前绑定、且车次就在事件所在交路上的：改派之后、重新绑定之前的停靠拿不到时刻，本站按计划停站。
   */
  @Override
  public Optional<Instant> boundDepartureAt(StationStopEvent event) {
    if (!settings.enabled() || event == null) {
      return Optional.empty();
    }
    return assignmentOf(event.trainName())
        .filter(assignment -> event.routeUuid().equals(Optional.of(assignment.routeId())))
        .flatMap(assignment -> plannedTime(assignment, event.stopIndex(), false));
  }

  /**
   * {@inheritDoc}
   *
   * <p>只认列车<b>此刻仍绑定</b>的那一趟：改派、下架、回起点重新匹配之后，旧车次的偏差不再算数——否则一辆已经不受时刻表约束的车会一直带着放宽的限速跑。
   */
  @Override
  public OptionalLong currentDelaySeconds(String trainName) {
    if (!settings.enabled()) {
      return OptionalLong.empty();
    }
    String key = keyOf(trainName);
    return matcher
        .get(key)
        .map(assignment -> delays.current(key, assignment.tripId()))
        .orElse(OptionalLong.empty());
  }

  /**
   * 晚点读数的“版本”：当前车次加上已记的到发次数。两次读 {@link #currentDelaySeconds}
   * 之间版本没变，说明其间没停过站、读数没更新（例如只经过道岔区）。没有车次时为空。
   */
  public Optional<String> delayStamp(String trainName) {
    if (!settings.enabled()) {
      return Optional.empty();
    }
    String key = keyOf(trainName);
    return matcher
        .get(key)
        .map(assignment -> assignment.tripId() + "#" + delays.marks(key, assignment.tripId()));
  }

  /** 查询某辆车的交路进度。 */
  public Optional<DutyProgress> dutyProgressOf(String trainName) {
    return ledger.progressOf(keyOf(trainName));
  }

  /**
   * 派车成功：按派出的那一班在起点（序号 0）绑定车次。
   *
   * <p>运营票带着车次；带客出入库票绑定自身的展示车次，纯走行票不绑定。折返复用的车在起点不经过门控，不在这里绑就要到第一个中途站才按时间匹配上，首段没有车次，站牌与车内都拿不到晚点。
   *
   * <p>手动提前出的车在计划时刻之前就派出、在车库等到点才走：绑定时的偏差按计划时刻算（不记成提前）。
   *
   * @param trainName 派出的列车（折返改名后的新名字）
   * @param intent 票据的交路意图
   * @param trip 运营票的车次；出入库票为空，按意图查询自身展示车次
   */
  public void bindDispatchedTrip(String trainName, TicketIntent intent, Optional<DueTrip> trip) {
    if (!settings.enabled() || intent == null) {
      return;
    }
    String key = keyOf(trainName);
    if (key == null) {
      return;
    }
    Optional<DueTrip> due = trip.or(() -> legTripOfIntent(intent));
    Instant now = clock.get();
    due.ifPresent(
        dispatched ->
            matcher
                .assignExact(
                    key,
                    trainName,
                    dispatched.timetable(),
                    dispatched.trip(),
                    dispatched.serviceDate(),
                    now.isBefore(dispatched.departure()) ? dispatched.departure() : now)
                .ifPresent(
                    assignment -> {
                      cancellations.revoke(
                          dispatched.timetable().id(),
                          dispatched.trip().id(),
                          dispatched.serviceDate());
                      ledger.startOrAdvance(key, dispatched.timetable(), dispatched.trip());
                    }));
    if (due.isEmpty() && intent.kind() == RouteOperationType.CREATE) {
      Optional.ofNullable(snapshot.byId().get(intent.timetableId()))
          .flatMap(table -> table.duty(intent.dutyId()))
          .filter(duty -> !duty.tripIds().isEmpty() && intent.tripIndex() < duty.tripCount())
          .ifPresent(
              duty ->
                  ledger.restoreProgress(
                      key, duty, intent.tripIndex(), duty.tripIds().get(intent.tripIndex())));
    }
  }

  /**
   * 跑完当前这一班后，这辆车接下来真会开的那一趟：交路里进度之后第一个还开得成的班次；剩下的都开不成时是带客回库班。
   *
   * <p>“开得成”与派车同一口径：已取消的不算；过了发车容差、它的票也不在了的不算——那一班不会再出票，车接的是后面那一班的票。
   * 开服或刚发布时表从半路开始生效，车按时间绑到的那一班之后常有几班早已过了时刻，不跳过它们，站牌就会把车的下一趟写成一班不会开的车。
   *
   * <p>只读：不建立绑定、不推进进度。换车、退役、解绑、重启后账本为空时自然为空。
   *
   * @param trainName 列车名
   * @return 下一趟（日期为起点发车所在的日历日）
   */
  public Optional<DueTrip> nextDepartureOf(String trainName) {
    Settings current = settings;
    if (!current.enabled()) {
      return Optional.empty();
    }
    String key = keyOf(trainName);
    if (key == null || ledger.isRetired(key)) {
      return Optional.empty();
    }
    Optional<DutyProgress> progress = ledger.progressOf(key);
    if (progress.isEmpty()) {
      // 刚解下、等着接子交路首班的车：还没绑上交路，下一趟就是钉给它的那一班
      return splitVehicles.pinnedDutyOf(key).flatMap(this::firstTripOf);
    }
    Optional<BoundDuty> bound = boundDuty(key, progress.get());
    if (bound.isEmpty()) {
      return Optional.empty();
    }
    BoundDuty duty = bound.get();
    for (int index = progress.get().assignedTrips(); index < duty.tripIds().size(); index++) {
      int at = index;
      Optional<DueTrip> due =
          duty.trip(at)
              .filter(trip -> ticketWaiting(duty, at) || !overdue(duty, trip, current))
              .map(trip -> dueTrip(duty.timetable(), trip, duty.key()))
              .filter(this::notCancelled);
      if (due.isPresent()) {
        return due;
      }
    }
    return returnLegAhead(key, progress.get(), current, true);
  }

  /** {@link #nextDepartureOf} 查不到下一趟的原因。 */
  public enum NoNextTripReason {
    /** 时刻表没开，或列车没有绑定交路（没按时刻表运行、重启后账本为空）。 */
    NOT_TIMETABLED,
    /** 列车已退出运营（换车、退役）。 */
    RETIRED,
    /** 交路的车次（含带客回库班）已全部跑完。 */
    DUTY_COMPLETE,
    /** 下一趟已过发车容差，不再由这辆车担当。 */
    OVERDUE,
    /** 下一趟已取消。 */
    CANCELLED
  }

  /**
   * 查不到下一趟的原因与相关车次。
   *
   * @param tripCode 过了发车容差或已取消的那一班；其余原因为空串
   */
  public record NoNextTrip(NoNextTripReason reason, String tripCode) {
    public NoNextTrip {
      Objects.requireNonNull(reason, "reason");
      tripCode = tripCode == null ? "" : tripCode;
    }
  }

  /**
   * {@link #nextDepartureOf} 为空时的原因：按同一口径看交路里进度之后的第一班（最后是带客回库班）为什么开不成。
   *
   * <p>只读。{@link #nextDepartureOf} 查得到时返回值没有意义。
   *
   * @param trainName 列车名
   */
  public NoNextTrip whyNoNextDeparture(String trainName) {
    Settings current = settings;
    String key = current.enabled() ? keyOf(trainName) : null;
    if (key == null) {
      return new NoNextTrip(NoNextTripReason.NOT_TIMETABLED, "");
    }
    if (ledger.isRetired(key)) {
      return new NoNextTrip(NoNextTripReason.RETIRED, "");
    }
    Optional<DutyProgress> progress = ledger.progressOf(key);
    Optional<BoundDuty> bound = progress.flatMap(found -> boundDuty(key, found));
    if (bound.isEmpty()) {
      return new NoNextTrip(NoNextTripReason.NOT_TIMETABLED, "");
    }
    BoundDuty duty = bound.get();
    for (int index = progress.get().assignedTrips(); index < duty.tripIds().size(); index++) {
      Optional<TimetableTrip> trip = duty.trip(index);
      if (trip.isEmpty()) {
        continue;
      }
      DueTrip due = dueTrip(duty.timetable(), trip.get(), duty.key());
      if (!notCancelled(due)) {
        return new NoNextTrip(NoNextTripReason.CANCELLED, trip.get().tripCode());
      }
      if (!ticketWaiting(duty, index) && overdue(duty, trip.get(), current)) {
        return new NoNextTrip(NoNextTripReason.OVERDUE, trip.get().tripCode());
      }
    }
    Optional<DueTrip> returnLeg =
        returnTripOf(duty.key())
            .filter(due -> !due.trip().id().equals(progress.get().lastTripId()));
    if (returnLeg.isPresent()) {
      DueTrip due = returnLeg.get();
      if (!notCancelled(due)) {
        return new NoNextTrip(NoNextTripReason.CANCELLED, due.trip().tripCode());
      }
      if (!returnTicketWaiting(duty.key())
          && !due.departure().plus(current.assignTolerance()).isAfter(clock.get())) {
        return new NoNextTrip(NoNextTripReason.OVERDUE, due.trip().tripCode());
      }
    }
    return new NoNextTrip(NoNextTripReason.DUTY_COMPLETE, "");
  }

  /**
   * 交路的带客回库班还开得成：还没跑过、没取消、没过发车容差。
   *
   * @param ticketCounts 回库票还在等车时也算开得成（晚点就晚发）；站牌用。回收的等待要有时刻上的尽头，不算
   */
  private Optional<DueTrip> returnLegAhead(
      String key, DutyProgress progress, Settings current, boolean ticketCounts) {
    Optional<DutyKey> dutyKey = boundDuty(key, progress).map(BoundDuty::key);
    return dutyKey
        .flatMap(this::returnTripOf)
        .filter(due -> !due.trip().id().equals(progress.lastTripId()))
        .filter(
            due ->
                (ticketCounts && returnTicketWaiting(dutyKey.get()))
                    || due.departure().plus(current.assignTolerance()).isAfter(clock.get()))
        .filter(this::notCancelled);
  }

  private boolean notCancelled(DueTrip due) {
    return cancellations.find(due.timetable().id(), due.trip().id(), due.serviceDate()).isEmpty();
  }

  /** 出票侧还有交路的回库票在等车。 */
  private boolean returnTicketWaiting(DutyKey key) {
    return pendingTicket.test(
        new TicketIntent(
            key.timetableId(), key.dutyId(), key.serviceDate(), RouteOperationType.RETURN, 0));
  }

  /**
   * 这张续班票（或回库票）在等的车：本交路的车还没跑到这一班时，返回它的列车名。
   *
   * <p>站牌据此把来车的晚点传过终点：这一班最早要等这辆车跑完上一班、在终点停完站才能开。
   *
   * @param intent 票据的交路意图
   * @return 等的那辆车；不是续班票、交路没有车、或车已经跑过这一班时为空
   */
  public Optional<String> awaitedVehicle(TicketIntent intent) {
    if (!awaitsOwnVehicle(intent)) {
      return Optional.empty();
    }
    return ledger.holderOf(intent.key()).map(ledger::displayName);
  }

  /** 交路的带客回库班（RETURN 线路上、属于这个交路的车次）。 */
  private Optional<DueTrip> returnTripOf(DutyKey key) {
    return legTripOf(key, RouteOperationType.RETURN);
  }

  /** 查询交路出入库展示车次，日期按实际发车所在的日历日计算。 */
  private Optional<DueTrip> legTripOf(DutyKey key, RouteOperationType kind) {
    Timetable timetable = snapshot.byId().get(key.timetableId());
    if (timetable == null) {
      return Optional.empty();
    }
    return timetable
        .duty(key.dutyId())
        .flatMap(duty -> timetable.legTrip(duty, kind))
        .map(trip -> dueTrip(timetable, trip, key));
  }

  /** 交路某个服务日里的一班：发车时刻按服务日算，日期换成起点发车所在的日历日（车次绑定与取消都按日历日）。 */
  private static DueTrip dueTrip(Timetable timetable, TimetableTrip trip, DutyKey key) {
    Instant departure = timetable.departureOnServiceDay(trip, key.serviceDate());
    return new DueTrip(
        timetable, trip, LocalDate.ofInstant(departure, timetable.zoneId()), departure);
  }

  /** 只比较本车现在能接的那一班。按票据的服务日和交路进度直接定位，避免从每张候选票再查整条待发队列。 进度落后、补车尚无进度或未确认最后一班的回库均交给原派车流程，不借排序跳班。 */
  public Optional<DueTrip> readyDepartureFor(TicketIntent intent, String trainName) {
    String name = keyOf(trainName);
    if (intent == null
        || name == null
        || ledger.isRetired(name)
        || ledger.bindingOf(name).filter(intent.key()::equals).isEmpty()) {
      return Optional.empty();
    }
    var progress = ledger.progressOf(name).filter(p -> p.dutyId().equals(intent.dutyId()));
    if (progress.isEmpty()) {
      return Optional.empty();
    }
    var state = progress.get();
    return switch (intent.kind()) {
      case CREATE -> Optional.empty();
      case OPERATION -> state.assignedTrips() == intent.tripIndex()
          ? tripOfIntent(intent)
          : Optional.empty();
      case RETURN -> state.assignedTrips() == state.plannedTrips()
          ? returnTripOf(intent.key()).filter(due -> !due.trip().id().equals(state.lastTripId()))
          : Optional.empty();
    };
  }

  /** 同站不同股道的两张已到点票是否宜先办后者。只读已有交路和已发布走行时分， 不预报、取消、重绑班次，也不向未到站车辆让车。过期慢车优先疏解。 */
  public boolean preferFollowingDeparture(
      DueTrip ahead, DueTrip behind, String stationKey, Instant now) {
    Settings current = settings;
    if (ahead == null
        || behind == null
        || now == null
        || !current.enabled()
        || !current.spawnEnabled()
        || !ahead.timetable().operatorId().equals(behind.timetable().operatorId())
        || !ahead.timetable().companyId().equals(behind.timetable().companyId())
        || !ahead
            .timetable()
            .serviceDayOf(ahead.trip(), ahead.serviceDate())
            .equals(behind.timetable().serviceDayOf(behind.trip(), behind.serviceDate()))
        || ahead.departure().isAfter(now)
        || behind.departure().isAfter(now)
        || !ahead.departure().plus(current.assignTolerance()).isAfter(now)
        || !behind.departure().plus(current.assignTolerance()).isAfter(now)
        || !notCancelled(ahead)
        || !notCancelled(behind)) {
      return false;
    }
    var slow = ahead.timetable().tripPlan(ahead.trip());
    var fast = behind.timetable().tripPlan(behind.trip());
    if (slow.isEmpty()
        || fast.isEmpty()
        || !fast.get().operation()
        || !TimetableConflictChecker.groupOf(slow.get().originNodeId()).equalsIgnoreCase(stationKey)
        || !TimetableConflictChecker.groupOf(fast.get().originNodeId()).equalsIgnoreCase(stationKey)
        || slow.get().baseRouteId().equals(fast.get().baseRouteId())) {
      return false;
    }
    var plans = platformPlans;
    return CorridorCatchUp.catchesOnDeparture(
        slow.get().stops(),
        fast.get().stops(),
        TimetableBuildOptions.DEFAULT_SEPARATION_SECONDS,
        plans.getOrDefault(ahead.trip().id(), Map.of()),
        plans.getOrDefault(behind.trip().id(), Map.of()));
  }

  /** 全部绑定快照。 */
  public List<TimetableAssignment> assignments() {
    return List.copyOf(matcher.assignments());
  }

  /**
   * 定期核对在网列车。交路最后一辆车确认消失时，按删车流程交接并结算车次。未知名单不等于已清车。
   *
   * <p>"在网"还包括随车保存了交路记录的离线编组（{@link #setDutyStore}）：它们仍拥有交路，不能当作消失而补出第二辆。 卸载时 {@link #release}
   * 提前返回留下的车次绑定与晚点账，等车被删、记录随之消失后由这里清掉。读记录失败时这一轮什么都不清。
   */
  public void retain(Collection<String> activeTrainNames) {
    if (activeTrainNames == null || dutyRecoveryPending) {
      return;
    }
    retain(activeTrainNames, false);
  }

  /** 复用信号巡检收尾的实时名单，尽量在替补出库窗口内发现漏报销毁。 每五秒最多比对一次车名，只有绑定缺席时才核对离线编组与折返改名。启动恢复、标记不可读时不推定失车。 */
  public void checkMissingOwners(Set<String> activeTrainNames, Instant now) {
    if (dutyStore == null
        || dutyRecoveryPending
        || !settings.enabled()
        || activeTrainNames == null
        || now == null
        || now.isBefore(nextOwnerCheck)
        || !ledger.hasBindings()) {
      return;
    }
    nextOwnerCheck = now.plusSeconds(5);
    retain(activeTrainNames, true);
  }

  private void retain(Collection<String> activeTrainNames, boolean onlyMissing) {
    Set<String> keep = new HashSet<>();
    for (String name : activeTrainNames) {
      String key = keyOf(name);
      if (key != null) {
        keep.add(key);
      }
    }
    if (onlyMissing && !ledger.hasMissingOwner(keep)) {
      return;
    }
    Set<DutyKey> saved = new HashSet<>();
    if (dutyStore != null) {
      try {
        dutyStore.forEachExisting(
            (name, token) -> {
              String key = keyOf(name);
              if (key != null) {
                keep.add(key);
                // 折返后新名可能尚未绑定。已有绑定的车由账本直接核对，避免重复解码。
                if (ledger.bindingOf(key).isEmpty()) {
                  token
                      .flatMap(DutyRecoveryToken::parse)
                      .map(DutyRecoveryToken::key)
                      .ifPresent(saved::add);
                }
              }
            });
      } catch (RuntimeException ex) {
        debugLogger.accept("TIMETABLE_RETAIN_SKIPPED error=" + ex);
        return;
      }
    }
    if (onlyMissing && !ledger.hasMissingOwner(keep)) {
      // 缺席者都在离线存储里，巡检无需再遍历车次、停站和晚点缓存。
      return;
    }
    // 先用完整归属和已服务站点办理交接，再静默丢弃折返旧名。不要把改名当成整趟取消。
    for (String key : ledger.lostOwners(keep, saved)) {
      String name = ledger.displayName(key);
      releaseVehicle(key, name, "train-gone");
    }
    matcher.retain(keep);
    ledger.retain(keep);
    servedStops.keySet().retainAll(keep);
    delays.retain(keep);
  }

  /**
   * 列车离开运行时管辖时释放绑定与交路进度。
   *
   * <p>车次还没跑完就离开的（销毁、异常清理），剩下的停车站登记为取消：已经发车的站不算，到了终点站就是跑完了。
   *
   * <p>交路后面还有班次的，交路登记为空缺交给替补（{@link #handOverDuty}）：替补赶得上的班次照常跑，赶不上的立即登记取消。
   */
  public void release(String trainName, String reason) {
    String key = keyOf(trainName);
    if (key == null) {
      return;
    }
    if (StationStopObserver.RELEASE_UNLOADED.equals(reason)) {
      // 卸载只是转入 TrainCarts 离线编组，归属与恢复标记均保留，不能签发缺车替补。
      return;
    }
    releaseVehicle(key, trainName, reason);
    ledger.release(key, trainName, reason);
  }

  /** 在删除进度前共用同一套车次结算与交路交接。离线核对只清内存，明确移除事件另行撤销随车标记。 */
  private void releaseVehicle(String key, String trainName, String reason) {
    splitVehicles.release(key);
    Optional<TimetableAssignment> released = matcher.release(key, reason);
    ServedStops served = servedStops.remove(key);
    released.ifPresent(assignment -> cancelRemainingStops(assignment, served, reason));
    handOverDuty(key, trainName, reason);
    closeDelays(key, trainName, "released:" + reason);
  }

  /**
   * 车没了、交路还有班：交路转成空缺，替补赶不上的班次立即登记取消。
   *
   * <p>清车或手动删车之后，交路不能就这么空着等后面每张票各自过容差再逐张作废（那要拖到末班，站牌与 API 一直报着不会来的车）。 空缺交给 {@link #replacementsDue}
   * 按交路换车的同一套口径派替补；从空缺起到替补能接的第一班之前的班次，替补无论如何赶不上， 此刻就发 {@link
   * TripCancellations.Reason#VEHICLE_REMOVED}（后面的票到期时同一班不会再记一次）。一辆替补都派不出（没有能送到起点的出库线路）时，
   * 剩下的班次全部取消；起点本身是车库的班次不取消——它自己的票会出车，出车即绑上交路。
   *
   * <p>只在按表出票时做：只扣车不出票（{@code spawn-enabled: false}）时没有替补可派，后面的班次仍可能被别的车按时间接上。 卸载（{@link
   * StationStopObserver#RELEASE_UNLOADED}）不算车没了：它在离线存储里，醒来还是它，交了替补同一交路就有两辆车。
   */
  private void handOverDuty(String key, String trainName, String reason) {
    Settings current = settings;
    if (!current.enabled()
        || !current.spawnEnabled()
        || StationStopObserver.RELEASE_UNLOADED.equals(reason)
        || ledger.progressOf(key).filter(progress -> !progress.exhausted()).isEmpty()) {
      // 跑完交路回库、从没跑过一班（实体化回滚）的车没有班次可交，不记空缺，免得每次正常回库都印一行"换下"。
      return;
    }
    Instant now = clock.get();
    ledger
        .registerLostDuty(key, "removed:" + reason, now)
        .ifPresent(vacancy -> cancelUncoverable(vacancy, trainName, reason, now, current));
  }

  private void cancelUncoverable(
      DutyLedger.Vacancy vacancy, String trainName, String reason, Instant now, Settings current) {
    cancelSkipped(
        vacancy,
        replacementFor(vacancy.key(), vacancy.fromIndex(), now, current),
        Optional.empty(),
        TripCancellations.Reason.VEHICLE_REMOVED,
        Optional.of(trainName),
        "duty-vacated:" + reason);
  }

  /**
   * 空缺交路里替补接不上的班次整趟取消：从空缺起到替补接起的那一班之前；派不出替补时到交路末班。起点是车库的班次不取消（它自己的票会出车）， 已有车接着的不取消。
   *
   * @param replacement 替补计划
   * @param notBefore 只取消计划发车不早于这一刻的班次；为空时不限
   * @param detail 诊断明细前缀，后面接替补从哪一班接起
   */
  private void cancelSkipped(
      DutyLedger.Vacancy vacancy,
      Optional<Replacement> replacement,
      Optional<Instant> notBefore,
      TripCancellations.Reason reason,
      Optional<String> trainName,
      String detail) {
    Snapshot active = snapshot;
    Timetable timetable = active.byId().get(vacancy.key().timetableId());
    VehicleDuty duty =
        timetable == null ? null : timetable.duty(vacancy.key().dutyId()).orElse(null);
    if (duty == null) {
      return;
    }
    List<UUID> ids = duty.tripIds();
    int coveredFrom = replacement.map(Replacement::tripIndex).orElse(ids.size());
    String fullDetail =
        detail
            + replacement
                .map(planned -> " replacement-from=" + planned.trip().tripCode())
                .orElse(" no-replacement");
    for (int j = Math.max(0, vacancy.fromIndex()); j < coveredFrom; j++) {
      TimetableTrip trip = timetable.trip(ids.get(j)).orElse(null);
      TimetableRoutePlan plan = trip == null ? null : timetable.tripPlan(trip).orElse(null);
      if (plan == null
          || startsAtDepot(plan)
          || active
              .relief()
              .get(timetable.id())
              .passengerFeeder(timetable, duty, j, plan)
              .filter(feeder -> startsWithCret(feeder).isEmpty())
              .isPresent()) {
        continue;
      }
      Instant departure = timetable.departureOnServiceDay(trip, vacancy.key().serviceDate());
      if (notBefore.filter(departure::isBefore).isPresent()) {
        continue;
      }
      // 取消登记、站牌与出票都按起点发车所在的日历日；交路身份用的是服务日，跨零点的班次两者差一天。
      LocalDate departureDate = LocalDate.ofInstant(departure, timetable.zoneId());
      OptionalInt origin = plan.firstStopAfter(-1);
      if (origin.isEmpty() || matcher.claimed(timetable.id(), trip.id(), departureDate)) {
        continue;
      }
      recordCancellation(
          new TripCancellations.Cancellation(
              timetable.id(),
              trip.id(),
              trip.tripCode(),
              trip.routeId(),
              departureDate,
              departure,
              TripCancellations.Scope.FULL,
              origin.getAsInt(),
              reason,
              trainName,
              fullDetail));
    }
  }

  /**
   * 记下列车在当前车次上停完了哪一站：发车才算这一站停完，到达车次终点站算整趟跑完。
   *
   * <p>由车站停靠观察者调用。只认当前绑定车次所在交路的事件：改派到别的交路之后、重新绑定之前的停靠不算旧车次的。
   *
   * <p>同时记晚点账：每次到发相对计划的偏差。到达终点站即结账。
   *
   * @param event 停靠事件
   * @param departure true 为发车，false 为到达
   */
  public void observeStop(StationStopEvent event, boolean departure) {
    String key = event == null ? null : keyOf(event.trainName());
    TimetableAssignment assignment = key == null ? null : matcher.get(key).orElse(null);
    if (assignment == null || !event.routeUuid().equals(Optional.of(assignment.routeId()))) {
      return;
    }
    Optional<Timetable> timetable = resolveTimetable(assignment);
    recordDelay(key, event, departure, assignment, timetable);
    int through = event.stopIndex();
    if (!departure) {
      OptionalInt terminating =
          timetable
              .flatMap(table -> table.routePlan(assignment.routeId()))
              .map(TimetableRoutePlan::terminatingSequence)
              .orElse(OptionalInt.empty());
      if (terminating.isEmpty() || through < terminating.getAsInt()) {
        return;
      }
      closeDelays(key, event.trainName(), "terminated");
    }
    servedStops.merge(key, ServedStops.of(assignment, through), ServedStops::advance);
  }

  /**
   * 记一次到发偏差；列车换了车次时，上一趟就此结账。
   *
   * <p>到站事件发生在列车停稳之后，而表定到达是压牌时刻（停稳与开门算在车站停车开销里）。两者差一个 {@link
   * Settings#arrivalSettle()}，不补上的话每一站到达都会凭空晚几秒。
   */
  private void recordDelay(
      String key,
      StationStopEvent event,
      boolean departure,
      TimetableAssignment assignment,
      Optional<Timetable> timetable) {
    Optional<Instant> planned =
        timetable.flatMap(
            table ->
                table
                    .tripByCode(assignment.tripCode())
                    .flatMap(
                        trip ->
                            departure
                                ? table.scheduledDeparture(
                                    trip, event.stopIndex(), assignment.serviceDate())
                                : table
                                    .scheduledArrival(
                                        trip, event.stopIndex(), assignment.serviceDate())
                                    .map(arrival -> arrival.plus(settings.arrivalSettle()))));
    if (planned.isEmpty()) {
      return;
    }
    long delay = Duration.between(planned.get(), event.at()).getSeconds();
    delays
        .record(key, assignment, new TripDelayLedger.Mark(event.stopIndex(), departure, delay))
        .ifPresent(summary -> debugLogger.accept(summary.logLine(event.trainName(), "rebound")));
    vacateIfHopeless(key, event.trainName(), delay, event.at());
  }

  /**
   * 严重晚点提前换车：晚点超过容差 + {@link #VACATE_MARGIN}，追赶也赶不上下一班；替补车能准点接上下一班时，现在就把车从交路上解下来，
   * 让替补车早一点出库。这一趟照常跑完，车到终点后没有交路，由回收带走。替补车不能准点接上下一班时不解——解了反而让原车连后面还接得上的班次也跑不了。
   */
  private void vacateIfHopeless(String key, String trainName, long delaySeconds, Instant now) {
    Settings current = settings;
    if (!current.spawnEnabled()
        || delaySeconds <= current.assignTolerance().plus(VACATE_MARGIN).toSeconds()) {
      return;
    }
    Optional<DutyKey> bound = ledger.bindingOf(key);
    Optional<DutyProgress> progress = ledger.progressOf(key).filter(p -> !p.exhausted());
    // 只在替补车能准点接上<b>下一班</b>时提前换：下一班替补也接不上准点，原车晚点跑说不定还在容差内（终点有折返余量时），换了反而丢班。
    if (bound.isPresent()
        && progress.isPresent()
        && replacementFor(bound.get(), progress.get().assignedTrips(), now, current)
            .filter(plan -> plan.tripIndex() == progress.get().assignedTrips())
            .isPresent()) {
      ledger.vacate(key, trainName, "late-" + delaySeconds + "s", now);
    }
  }

  private void closeDelays(String key, String trainName, String reason) {
    delays.close(key).ifPresent(summary -> debugLogger.accept(summary.logLine(trainName, reason)));
  }

  /**
   * 一趟到点没有派出车的车次登记为整趟取消：票过了容差作废，或服务器卡顿超过追补上限被跳过。
   *
   * <p>这趟车已经有车绑着（重启后留在线上的车在门控上接了它）时不算取消。
   *
   * @param due 车次
   * @param detail 诊断明细
   */
  public void cancelUndispatched(DueTrip due, String detail) {
    if (due == null
        || !settings.enabled()
        || !snapshot.byId().containsKey(due.timetable().id())
        || matcher.claimed(due.timetable().id(), due.trip().id(), due.serviceDate())) {
      return;
    }
    OptionalInt origin =
        due.timetable()
            .routePlan(due.trip().routeId())
            .map(plan -> plan.firstStopAfter(-1))
            .orElse(OptionalInt.empty());
    if (origin.isEmpty()) {
      return;
    }
    recordCancellation(
        new TripCancellations.Cancellation(
            due.timetable().id(),
            due.trip().id(),
            due.trip().tripCode(),
            due.trip().routeId(),
            due.serviceDate(),
            due.departure(),
            TripCancellations.Scope.FULL,
            origin.getAsInt(),
            TripCancellations.Reason.NOT_DISPATCHED,
            Optional.empty(),
            detail));
  }

  /** 车次没跑完车就离开了：从第一个还没发车的停车站起登记取消；一站都没开出就是整趟取消。 */
  private void cancelRemainingStops(
      TimetableAssignment assignment, ServedStops served, String reason) {
    Timetable timetable = resolveTimetable(assignment).orElse(null);
    TimetableTrip trip =
        timetable == null ? null : timetable.trip(assignment.tripId()).orElse(null);
    TimetableRoutePlan plan = trip == null ? null : timetable.tripPlan(trip).orElse(null);
    if (plan == null) {
      return;
    }
    // 没有停靠记录时从绑定的那一站算起：绑定发生在该站的门控上，那时还没发车；更早的站不是这辆车跑的，不算。
    int through =
        served != null && served.sameTrip(assignment)
            ? served.through()
            : assignment.assignedAtStopIndex() - 1;
    OptionalInt first = plan.firstStopAfter(through);
    if (first.isEmpty()) {
      return;
    }
    boolean untouched = plan.firstStopAfter(-1).equals(first);
    recordCancellation(
        new TripCancellations.Cancellation(
            timetable.id(),
            trip.id(),
            trip.tripCode(),
            trip.routeId(),
            assignment.serviceDate(),
            trip.departureAt(assignment.serviceDate(), timetable.zoneId()),
            untouched ? TripCancellations.Scope.FULL : TripCancellations.Scope.PARTIAL,
            first.getAsInt(),
            TripCancellations.Reason.VEHICLE_REMOVED,
            Optional.of(assignment.trainName()),
            reason));
  }

  private void recordCancellation(TripCancellations.Cancellation cancellation) {
    Optional<TripCancellations.Cancellation> recorded = cancellations.record(cancellation);
    if (recorded.isEmpty()) {
      return;
    }
    debugLogger.accept(
        "TIMETABLE_TRIP_CANCELLED trip="
            + cancellation.tripCode()
            + " date="
            + cancellation.serviceDate()
            + " scope="
            + cancellation.scope()
            + " fromStop="
            + cancellation.firstCancelledStopSequence()
            + " reason="
            + cancellation.reason()
            + " train="
            + cancellation.trainName().orElse("-")
            + " detail="
            + cancellation.detail());
    try {
      cancellationListener.accept(cancellation);
    } catch (RuntimeException ex) {
      debugLogger.accept("TIMETABLE_TRIP_CANCELLED_LISTENER_FAILED error=" + ex);
    }
  }

  /** 同一张表的同一日只算一次时区与零点。计划均为整秒，端点取 epoch 秒向下取整仍保持左开右闭。 交路的出入库允许负秒或超过一天，不能对它们按 24 小时取模。 */
  private record ServiceWindow(LocalDate date, long midnight, long after, long through) {
    static ServiceWindow of(Timetable table, LocalDate date, Instant from, Instant to) {
      long midnight = date.atStartOfDay(table.zoneId()).toEpochSecond();
      return new ServiceWindow(
          date, midnight, from.getEpochSecond() - midnight, to.getEpochSecond() - midnight);
    }

    boolean contains(int second) {
      return second > after && second <= through;
    }

    Instant at(int second) {
      return Instant.ofEpochSecond(midnight + second);
    }
  }

  /**
   * 取出计划发车时间落在 {@code (from, to]} 内的车次，供发车侧出票。
   *
   * <p>窗口是半开的，且由调用方保存上次的 {@code from}，因此同一趟车不会被出两次票——这正是"按表运行"与 headway 出票最大的区别：headway
   * 是"每隔多久来一趟"，时刻表是"这一趟只发一次"。
   *
   * @param from 上次轮询时间（不含）
   * @param to 本次轮询时间（含）
   * @return 到点车次，按计划发车时间升序
   */
  public List<DueTrip> dueTrips(Instant from, Instant to) {
    Settings current = settings;
    if (!current.enabled() || !current.spawnEnabled() || from == null || to == null) {
      return List.of();
    }
    // 限制单次窗口长度：服务器停了一整天再启动，不应该把这一天的车全部补发出来。
    Instant catchUpFrom = to.minus(current.maxCatchUp());
    if (!catchUpFrom.isAfter(from)) {
      return tripsBetween(from, to);
    }
    // 追补上限之外的车次不会再出票，就此取消。
    for (DueTrip skipped : tripsBetween(from, catchUpFrom)) {
      cancelUndispatched(skipped, "catch-up-limit");
    }
    return tripsBetween(catchUpFrom, to);
  }

  /**
   * 取出计划发车时间落在 {@code (from, to]} 内的车次，不做任何开关与窗口裁剪。
   *
   * <p>供 ETA 预测这类"只是想知道接下来会发什么车"的只读消费者使用；出票请走 {@link #dueTrips(Instant, Instant)}。
   *
   * @param from 窗口起点（不含）
   * @param to 窗口终点（含）
   * @return 车次，按计划发车时间升序
   */
  public List<DueTrip> tripsBetween(Instant from, Instant to) {
    if (from == null || to == null || !to.isAfter(from)) {
      return List.of();
    }
    List<DueTrip> out = new ArrayList<>();
    for (Timetable timetable : snapshot.timetables()) {
      LocalDate today = LocalDate.ofInstant(to, timetable.zoneId());
      for (int offset : SERVICE_DATE_OFFSETS) {
        var window = ServiceWindow.of(timetable, today.plusDays(offset), from, to);
        if (window.through() < 0 || window.after() >= TimetableTrip.SECONDS_PER_DAY - 1) {
          continue;
        }
        for (TimetableTrip trip : timetable.trips()) {
          int second = trip.departureSecondOfDay();
          // 先按秒排除窗口外的车次，再辨认由交路两端另行出票的带客出入库。
          if (window.contains(second) && !timetable.isLegTrip(trip)) {
            out.add(new DueTrip(timetable, trip, window.date(), window.at(second)));
          }
        }
      }
    }
    out.sort(Comparator.comparing(DueTrip::departure).thenComparing(due -> due.trip().tripCode()));
    return List.copyOf(out);
  }

  /**
   * 取出计划发出时间落在 {@code (from, to]} 内的出库/回库走行票，供发车侧出票。
   *
   * <p>出库票在 duty 的 {@link VehicleDuty#plannedStartSecondOfDay()} 发出：它比首班发车早"车库到首站的走行 + 就绪时间"，
   * 否则首班必然晚点。回库票在 {@link VehicleDuty#returnSecondOfDay()} 发出。 两端 route 自带 CRET/DSTY 的 duty
   * 没有对应的走行票。
   *
   * @param from 上次轮询时间（不含）
   * @param to 本次轮询时间（含）
   * @return 到点走行票，按发出时间升序
   */
  public List<DueLeg> dueLegs(Instant from, Instant to) {
    Settings current = settings;
    if (!current.enabled() || !current.spawnEnabled() || from == null || to == null) {
      return List.of();
    }
    Instant windowStart =
        to.minus(current.maxCatchUp()).isAfter(from) ? to.minus(current.maxCatchUp()) : from;
    return legsBetween(windowStart, to);
  }

  /**
   * 取出计划发出时间落在 {@code (from, to]} 内的出库/回库走行票，不做任何开关与窗口裁剪。
   *
   * @param from 窗口起点（不含）
   * @param to 窗口终点（含）
   * @return 走行票，按发出时间升序
   */
  public List<DueLeg> legsBetween(Instant from, Instant to) {
    if (from == null || to == null || !to.isAfter(from)) {
      return List.of();
    }
    List<DueLeg> out = new ArrayList<>();
    for (Timetable timetable : snapshot.timetables()) {
      LocalDate today = LocalDate.ofInstant(to, timetable.zoneId());
      for (int offset : SERVICE_DATE_OFFSETS) {
        LocalDate date = today.plusDays(offset);
        var window = ServiceWindow.of(timetable, date, from, to);
        for (VehicleDuty duty : timetable.duties()) {
          int start = duty.plannedStartSecondOfDay();
          if (window.contains(start) && duty.createRouteId().isPresent()) {
            out.add(
                new DueLeg(
                    timetable,
                    duty,
                    RouteOperationType.CREATE,
                    duty.createRouteId().get(),
                    date,
                    window.at(start)));
          }
          int end = duty.returnSecondOfDay();
          if (window.contains(end) && duty.returnRouteId().isPresent()) {
            out.add(
                new DueLeg(
                    timetable,
                    duty,
                    RouteOperationType.RETURN,
                    duty.returnRouteId().get(),
                    date,
                    window.at(end)));
          }
        }
      }
    }
    out.sort(
        Comparator.comparing(DueLeg::departure)
            .thenComparing(due -> due.duty().dutyCode())
            .thenComparing(due -> due.kind().name()));
    return List.copyOf(out);
  }

  /**
   * 取出计划到达车库时刻落在 {@code (from, to]} 内的交路，供手动提前出车判断车库股道会不会被占着挡住回库的车。
   *
   * @param from 窗口起点（不含）
   * @param to 窗口终点（含）
   * @return 回库，按计划到达时刻升序
   */
  public List<DueArrival> depotArrivalsBetween(Instant from, Instant to) {
    if (from == null || to == null || !to.isAfter(from)) {
      return List.of();
    }
    List<DueArrival> out = new ArrayList<>();
    for (Timetable timetable : snapshot.timetables()) {
      for (VehicleDuty duty : timetable.duties()) {
        if (duty.coupling().endsByJoin()
            || (duty.returnRouteId().isEmpty() && duty.tripIds().isEmpty())) {
          // 以联挂结束的车并进别的车，不进车库
          continue;
        }
        Optional<UUID> routeId =
            duty.returnRouteId()
                .or(
                    () ->
                        timetable
                            .trip(duty.tripIds().get(duty.tripIds().size() - 1))
                            .map(TimetableTrip::routeId));
        for (int offset : SERVICE_DATE_OFFSETS) {
          LocalDate date = LocalDate.ofInstant(to, timetable.zoneId()).plusDays(offset);
          Instant at =
              date.atStartOfDay(timetable.zoneId())
                  .toInstant()
                  .plusSeconds(duty.plannedEndSecondOfDay());
          if (at.isAfter(from) && !at.isAfter(to)) {
            out.add(new DueArrival(timetable, duty, date, routeId, at));
          }
        }
      }
    }
    out.sort(Comparator.comparing(DueArrival::at).thenComparing(due -> due.duty().dutyCode()));
    return List.copyOf(out);
  }

  /** 运行态汇总，供 {@code /fta timetable status} 使用。 */
  public StatusSnapshot status() {
    Instant now = clock.get();
    List<DeviationEntry> deviations = new ArrayList<>();
    for (TimetableAssignment assignment : matcher.assignments()) {
      Optional<Timetable> timetableOpt = resolveTimetable(assignment);
      Optional<TimetableTrip> tripOpt =
          timetableOpt.flatMap(timetable -> timetable.tripByCode(assignment.tripCode()));
      if (tripOpt.isEmpty()) {
        continue;
      }
      DutyProgress progress = ledger.progressOf(keyOf(assignment.trainName())).orElse(null);
      deviations.add(
          new DeviationEntry(
              assignment.trainName(),
              assignment.tripCode(),
              tripOpt.get().departureText(),
              assignment.initialDeviationSeconds(),
              Duration.between(assignment.assignedAt(), now).toSeconds(),
              progress == null ? "-" : progress.describe()));
    }
    deviations.sort(Comparator.comparing(DeviationEntry::trainName));
    return new StatusSnapshot(
        settings.enabled(),
        settings.spawnEnabled(),
        snapshot.timetables().size(),
        snapshot.byRoute().size(),
        matcher.assignMisses(),
        List.copyOf(deviations));
  }

  private Optional<TimetableAssignment> assign(
      String key,
      UUID routeId,
      List<Timetable> timetables,
      StationStopEvent event,
      Settings current) {
    Optional<DutyKey> bound = ledger.bindingOf(key);
    // 车型只在就近匹配时用（没绑交路的车）；已绑交路的车门控每秒都问，不必每次读车上标签。
    Optional<TripMatcher.Match> matched =
        matcher.match(
            key,
            routeId,
            timetables,
            event,
            current,
            bound,
            duty -> ledger.heldByOther(duty, key),
            bound.isPresent() ? Optional.empty() : consistOfVehicle(event.trainName()));
    if (matched.isEmpty()) {
      return Optional.empty();
    }
    TripMatcher.Match match = matched.get();
    // 取消之后又有车接上了这趟车（重启后留在线上的车、晚到的车）：站牌恢复正常。
    cancellations.revoke(
        match.timetable().id(), match.trip().id(), match.assignment().serviceDate());
    Optional<DutyKey> filling = match.duty().filter(ledger::isVacant);
    changeDuty(
        key,
        () -> {
          ledger.startOrAdvance(key, match.timetable(), match.trip());
          match
              .duty()
              .ifPresent(duty -> ledger.bind(event.trainName(), key, duty, "trip-assigned"));
        });
    // 空缺的交路被线上的车按时刻接回（交路记录没恢复上的幸存车）：替补阶段给它后面班次登记的取消一并撤销，这辆车会接着跑。
    filling
        .filter(duty -> ledger.bindingOf(key).filter(duty::equals).isPresent())
        .ifPresent(duty -> revokeFrom(match.timetable(), duty, match.trip()));
    return Optional.of(match.assignment());
  }

  /** 撤销交路里从 {@code from} 这一班起各班的取消登记（按起点发车所在的日历日，与登记同一口径）。 */
  private void revokeFrom(Timetable timetable, DutyKey duty, TimetableTrip from) {
    List<UUID> ids = timetable.duty(duty.dutyId()).map(VehicleDuty::tripIds).orElse(List.of());
    int start = ids.indexOf(from.id());
    for (int j = Math.max(0, start); start >= 0 && j < ids.size(); j++) {
      timetable
          .trip(ids.get(j))
          .ifPresent(
              trip ->
                  cancellations.revoke(
                      timetable.id(),
                      trip.id(),
                      LocalDate.ofInstant(
                          timetable.departureOnServiceDay(trip, duty.serviceDate()),
                          timetable.zoneId())));
    }
  }

  /** 自启动以来绑定失败的累计次数。 */
  public long assignMisses() {
    return matcher.assignMisses();
  }

  private Optional<Timetable> resolveTimetable(TimetableAssignment assignment) {
    if (assignment == null) {
      return Optional.empty();
    }
    return Optional.ofNullable(snapshot.byId().get(assignment.timetableId()));
  }

  private void clearAssignments(String reason) {
    recoveredDepartures.clear();
    servedStops.clear();
    delays.clear();
    if (matcher.isEmpty() && ledger.isEmpty()) {
      matcher.clear();
      return;
    }
    int size = matcher.clear();
    ledger.clear();
    debugLogger.accept("TIMETABLE_CLEAR assignments=" + size + " reason=" + reason);
  }

  /** 时刻表被删除或下架后，残留的占用必须一起清掉，否则那趟车会永远"已被占用"。 */
  private void dropClaimsOutsideSnapshot(Snapshot next) {
    Set<String> released = new HashSet<>();
    matcher.dropOutside(next.byId().keySet(), released::add);
    ledger.dropOutside(next.byId().keySet(), released);
    released.forEach(key -> closeDelays(key, key, "timetable-unpublished"));
    cancellations.retainTimetables(next.byId().keySet());
    skippedStops.retainTimetables(next.byId().keySet());
    splitVehicles.retainTimetables(next.byId().keySet());
  }

  private static String keyOf(String trainName) {
    if (trainName == null) {
      return null;
    }
    String trimmed = trainName.trim();
    return trimmed.isEmpty() ? null : trimmed.toLowerCase(Locale.ROOT);
  }

  /**
   * 某辆车在某趟车上已停完的最后一站。
   *
   * @param timetableId 时刻表
   * @param tripId 车次
   * @param serviceDate 起点发车所在日期
   * @param through 已停完的最后一个停靠序号（到达终点站时即终点序号）
   */
  private record ServedStops(UUID timetableId, UUID tripId, LocalDate serviceDate, int through) {

    static ServedStops of(TimetableAssignment assignment, int through) {
      return new ServedStops(
          assignment.timetableId(), assignment.tripId(), assignment.serviceDate(), through);
    }

    boolean sameTrip(TimetableAssignment assignment) {
      return sameTrip(assignment.timetableId(), assignment.tripId(), assignment.serviceDate());
    }

    /** 同一趟车只往前推；换了车次就从新记录重来。 */
    ServedStops advance(ServedStops next) {
      return sameTrip(next.timetableId, next.tripId, next.serviceDate) && through >= next.through
          ? this
          : next;
    }

    private boolean sameTrip(UUID otherTimetable, UUID otherTrip, LocalDate otherDate) {
      return timetableId.equals(otherTimetable)
          && tripId.equals(otherTrip)
          && serviceDate.equals(otherDate);
    }
  }

  /** 一份快照里已发布的表及其版本（更新时刻）：重载前后相同就是表没换。 */
  private static Map<UUID, Instant> versionsOf(Snapshot snapshot) {
    Map<UUID, Instant> versions = new HashMap<>();
    for (Timetable timetable : snapshot.timetables()) {
      versions.put(timetable.id(), timetable.updatedAt());
    }
    return versions;
  }

  /** 已发布时刻表的只读索引。 */
  record Snapshot(
      List<Timetable> timetables,
      Map<UUID, Timetable> byId,
      Map<UUID, List<Timetable>> byRoute,
      Map<UUID, DutyRelief> relief) {

    static Snapshot empty() {
      return new Snapshot(List.of(), Map.of(), Map.of(), Map.of());
    }

    static Snapshot of(List<Timetable> published) {
      List<Timetable> kept =
          published == null
              ? List.of()
              : published.stream().filter(Objects::nonNull).filter(Timetable::published).toList();
      Map<UUID, Timetable> byId = new HashMap<>();
      Map<UUID, List<Timetable>> byRoute = new LinkedHashMap<>();
      for (Timetable timetable : kept) {
        byId.put(timetable.id(), timetable);
        for (UUID routeId : timetable.managedRouteIds()) {
          byRoute.computeIfAbsent(routeId, key -> new ArrayList<>()).add(timetable);
        }
      }
      Map<UUID, List<Timetable>> frozen = new LinkedHashMap<>();
      byRoute.forEach((route, list) -> frozen.put(route, List.copyOf(list)));
      // 装载期建好补车索引，和线路一起原子替换。信号巡检或首次失车都不扫描整张表。
      Map<UUID, DutyRelief> relief = new HashMap<>();
      byId.forEach((id, table) -> relief.put(id, new DutyRelief(table)));
      return new Snapshot(
          List.copyOf(kept), Map.copyOf(byId), Map.copyOf(frozen), Map.copyOf(relief));
    }
  }

  /**
   * 一辆车在当前交路上的进度。
   *
   * @param dutyId 交路 UUID
   * @param dutyCode 交路编号
   * @param plannedTrips 该交路计划承担的班次数（有限，构建时就夹住了）
   * @param assignedTrips 跑到了交路里的第几班，含正在跑的那一班；按班次在交路里的位置算，不按指派次数数
   * @param lastTripId 最近一次指派的班次，用于识别"换了一班"而不是同一班的重复查询
   */
  public record DutyProgress(
      UUID dutyId, String dutyCode, int plannedTrips, int assignedTrips, UUID lastTripId) {

    public DutyProgress {
      Objects.requireNonNull(dutyId, "dutyId");
      Objects.requireNonNull(lastTripId, "lastTripId");
      dutyCode = dutyCode == null ? "" : dutyCode;
      plannedTrips = Math.max(0, plannedTrips);
      assignedTrips = Math.max(0, assignedTrips);
    }

    /** 跑到了交路里的第 {@code position} 班：进度只进不退，同一班的重复查询不会把它拉回去。 */
    DutyProgress reached(UUID tripId, int position) {
      return new DutyProgress(
          dutyId, dutyCode, plannedTrips, Math.max(assignedTrips, position), tripId);
    }

    /** 交路是否已经用完额度。 */
    public boolean exhausted() {
      return assignedTrips >= plannedTrips;
    }

    /** 供诊断输出的简述。 */
    public String describe() {
      return dutyCode + " " + assignedTrips + "/" + plannedTrips;
    }
  }

  /**
   * 到点待发的车次。
   *
   * @param timetable 所属时刻表
   * @param trip 车次
   * @param serviceDate 服务日期
   * @param departure 绝对计划发车时间
   */
  public record DueTrip(
      Timetable timetable, TimetableTrip trip, LocalDate serviceDate, Instant departure) {}

  /**
   * 到点待发的出库/回库走行票。
   *
   * @param timetable 所属时刻表
   * @param duty 所属车辆交路
   * @param kind {@code CREATE} 或 {@code RETURN}
   * @param routeId 走行线路
   * @param serviceDate 服务日期
   * @param departure 绝对发出时间
   */
  public record DueLeg(
      Timetable timetable,
      VehicleDuty duty,
      RouteOperationType kind,
      UUID routeId,
      LocalDate serviceDate,
      Instant departure) {

    /** 供票据 serviceTripId 与日志使用的稳定标识。 */
    public String code() {
      return duty.dutyCode() + "-" + kind.name();
    }
  }

  /**
   * 一个交路按时刻表到达车库。
   *
   * @param timetable 所属时刻表
   * @param duty 交路
   * @param serviceDate 服务日期
   * @param routeId 回库所走的线路：回库走行，没有时为末班线路（以销毁收尾）
   * @param at 计划到达车库的时刻
   */
  public record DueArrival(
      Timetable timetable,
      VehicleDuty duty,
      LocalDate serviceDate,
      Optional<UUID> routeId,
      Instant at) {}

  /**
   * 解编时主干车在表上的情况。
   *
   * @param bound 主干车绑着时刻表交路
   * @param child 这一班生出的子交路；表上这一班不拆时为空
   * @param tripless 子交路没有班次（只回库）
   */
  public record SplitPlan(boolean bound, Optional<DutyKey> child, boolean tripless) {

    /** 车没绑交路：按无表处理。 */
    public static final SplitPlan UNBOUND = new SplitPlan(false, Optional.empty(), false);

    /** 车绑着交路，表上这一班不拆。 */
    public static final SplitPlan NONE = new SplitPlan(true, Optional.empty(), false);

    /** 表上这一班不拆（车绑着交路、却没有生出子交路）。 */
    public boolean skips() {
      return bound && child.isEmpty();
    }
  }

  /**
   * 表上还没出车的一班。
   *
   * @param routeId 那一班跑的交路
   * @param split 那一班拆不拆
   */
  public record PlannedTrip(UUID routeId, SplitPlan split) {

    public PlannedTrip {
      Objects.requireNonNull(routeId, "routeId");
      Objects.requireNonNull(split, "split");
    }
  }

  /**
   * 表上还没出车的一班在联挂里的情况（{@link #plannedJoinOf}）。
   *
   * @param routeId 这一班跑的交路
   * @param trunkRouteId 主干交路
   * @param feederRouteId 回程支线交路
   * @param trunk 这一班是主干；否则是回程支线
   * @param trunkConsist 主干车底联挂之前的出车编组；表上没定车型时为空
   * @param feederConsist 回程支线车底的编组；表上没定车型时为空
   */
  public record PlannedJoin(
      UUID routeId,
      UUID trunkRouteId,
      UUID feederRouteId,
      boolean trunk,
      Optional<String> trunkConsist,
      Optional<String> feederConsist) {

    public PlannedJoin {
      Objects.requireNonNull(routeId, "routeId");
      Objects.requireNonNull(trunkRouteId, "trunkRouteId");
      Objects.requireNonNull(feederRouteId, "feederRouteId");
      trunkConsist = trunkConsist == null ? Optional.empty() : trunkConsist;
      feederConsist = feederConsist == null ? Optional.empty() : feederConsist;
    }
  }

  /**
   * 联挂时主干车在表上的情况。
   *
   * @param bound 主干车绑着时刻表交路
   * @param feeder 这一班并进来的交路；表上这一班不挂时为空
   * @param feederTrain 那条交路此刻的车；还没有车时为空
   */
  public record JoinPlan(boolean bound, Optional<DutyKey> feeder, Optional<String> feederTrain) {

    /** 车没绑交路：按无表处理。 */
    public static final JoinPlan UNBOUND = new JoinPlan(false, Optional.empty(), Optional.empty());

    /** 车绑着交路，表上这一班不挂。 */
    public static final JoinPlan NONE = new JoinPlan(true, Optional.empty(), Optional.empty());
  }

  /**
   * 回程支线车要并进的那一班主干。
   *
   * @param coming 主干还会来
   * @param train 跑那一班的主干车；主干交路还没出车时为空
   * @param duty 主干交路；不会来时为空
   * @param tripIndex 那一班是主干交路的第几班（0 起）；不会来时为 -1
   */
  public record JoinTrunk(
      boolean coming, Optional<String> train, Optional<DutyKey> duty, int tripIndex) {

    /** 主干不会来了：那一班取消了、跑过去了，或主干交路误了首班。 */
    public static final JoinTrunk NOT_COMING =
        new JoinTrunk(false, Optional.empty(), Optional.empty(), -1);

    /** 这张票开的就是那一班：同一交路、同一班次的运营票（出库走行票开的是出库线路，不算）。 */
    public boolean runBy(TicketIntent intent) {
      return coming
          && intent != null
          && intent.kind() == RouteOperationType.OPERATION
          && intent.tripIndex() == tripIndex
          && duty.filter(intent.key()::equals).isPresent();
    }

    public JoinTrunk {
      train = train == null ? Optional.empty() : train;
      duty = duty == null ? Optional.empty() : duty;
    }
  }

  /**
   * 一个交路在某一天的身份。
   *
   * @param timetableId 所属时刻表
   * @param dutyId 交路
   * @param serviceDate 服务日期
   */
  public record DutyKey(UUID timetableId, UUID dutyId, LocalDate serviceDate) {
    public DutyKey {
      Objects.requireNonNull(timetableId, "timetableId");
      Objects.requireNonNull(dutyId, "dutyId");
      Objects.requireNonNull(serviceDate, "serviceDate");
    }

    /** 只解析持久化标记的交路归属，不恢复进度，也不读取或修改运行中的账本。 */
    public static Optional<DutyKey> fromRecoveryToken(String value) {
      return DutyRecoveryToken.parse(value).map(DutyRecoveryToken::key);
    }

    /** 日志用简述。 */
    public String describe() {
      return dutyId + "@" + serviceDate;
    }
  }

  /**
   * 一张表定票据的交路意图：它属于哪个交路、是哪一种票、是第几班。
   *
   * @param timetableId 所属时刻表
   * @param dutyId 交路
   * @param serviceDate 服务日期
   * @param kind CREATE / OPERATION / RETURN
   * @param tripIndex 运营票在交路里的序号（0 为首班）；走行票为 0
   */
  public record TicketIntent(
      UUID timetableId,
      UUID dutyId,
      LocalDate serviceDate,
      RouteOperationType kind,
      int tripIndex) {
    public TicketIntent {
      Objects.requireNonNull(timetableId, "timetableId");
      Objects.requireNonNull(dutyId, "dutyId");
      Objects.requireNonNull(serviceDate, "serviceDate");
      kind = kind == null ? RouteOperationType.OPERATION : kind;
      tripIndex = Math.max(0, tripIndex);
    }

    public DutyKey key() {
      return new DutyKey(timetableId, dutyId, serviceDate);
    }
  }

  /**
   * 单辆车的表定偏差。
   *
   * @param trainName 列车名
   * @param tripCode 车次号
   * @param plannedDeparture 起点计划发车时刻
   * @param initialDeviationSeconds 绑定时偏差（正数为晚点）
   * @param assignedAgoSeconds 绑定至今的秒数
   * @param duty 交路进度简述
   */
  public record DeviationEntry(
      String trainName,
      String tripCode,
      String plannedDeparture,
      long initialDeviationSeconds,
      long assignedAgoSeconds,
      String duty) {}

  /**
   * 运行态汇总。
   *
   * @param enabled 按表运行总开关
   * @param spawnEnabled 是否由时刻表驱动发车
   * @param publishedTimetables 已发布时刻表数
   * @param managedRoutes 受管辖的 route 数
   * @param assignMisses 自启动以来绑不上车次的累计次数（详情看 {@code TIMETABLE_ASSIGN_MISS} 日志）
   * @param deviations 当前绑定的列车偏差
   */
  public record StatusSnapshot(
      boolean enabled,
      boolean spawnEnabled,
      int publishedTimetables,
      int managedRoutes,
      long assignMisses,
      List<DeviationEntry> deviations) {}

  /**
   * 按表运行的运行时配置。
   *
   * @param enabled 总开关；关闭时本类对调度层完全透明
   * @param spawnEnabled 是否由时刻表驱动发车出票
   * @param maxHold 早到列车最多被扣留多久
   * @param assignTolerance 匹配车次时允许的最大偏差
   * @param maxCatchUp 发车侧单次轮询最多回补多长时间窗口
   * @param arrivalSettle 压牌到停稳的时长：到站事件在停稳之后才发生，晚点账据此把表定到达换算到同一时刻
   * @param maxDelay 晚点上限：交路上的下一班晚过计划发车这么久还没开出，车就从交路上解下（{@link #replacementsDue}）；0 表示不限
   */
  public record Settings(
      boolean enabled,
      boolean spawnEnabled,
      Duration maxHold,
      Duration assignTolerance,
      Duration maxCatchUp,
      Duration arrivalSettle,
      Duration maxDelay) {

    public Settings {
      maxHold = maxHold == null || maxHold.isNegative() ? Duration.ZERO : maxHold;
      assignTolerance =
          assignTolerance == null || assignTolerance.isNegative() ? Duration.ZERO : assignTolerance;
      maxCatchUp = maxCatchUp == null || maxCatchUp.isNegative() ? Duration.ZERO : maxCatchUp;
      arrivalSettle =
          arrivalSettle == null || arrivalSettle.isNegative() ? Duration.ZERO : arrivalSettle;
      maxDelay = maxDelay == null || maxDelay.isNegative() ? Duration.ZERO : maxDelay;
    }

    /** 不设晚点上限；测试与未接配置的调用方用。 */
    public Settings(
        boolean enabled,
        boolean spawnEnabled,
        Duration maxHold,
        Duration assignTolerance,
        Duration maxCatchUp,
        Duration arrivalSettle) {
      this(
          enabled,
          spawnEnabled,
          maxHold,
          assignTolerance,
          maxCatchUp,
          arrivalSettle,
          Duration.ZERO);
    }

    /** 不区分压牌与停稳（{@code arrivalSettle} 为 0）；测试与未接配置的调用方用。 */
    public Settings(
        boolean enabled,
        boolean spawnEnabled,
        Duration maxHold,
        Duration assignTolerance,
        Duration maxCatchUp) {
      this(enabled, spawnEnabled, maxHold, assignTolerance, maxCatchUp, Duration.ZERO);
    }

    /** 关闭状态：按表运行完全不参与。 */
    public static Settings disabled() {
      return new Settings(false, false, Duration.ZERO, Duration.ZERO, Duration.ZERO);
    }
  }
}
