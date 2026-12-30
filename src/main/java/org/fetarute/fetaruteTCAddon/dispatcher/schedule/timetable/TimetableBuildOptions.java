package org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable;

import java.time.Duration;
import java.time.ZoneId;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.plan.Band;

/**
 * 构建时刻表的参数。
 *
 * <p>全部是运营口径的输入，没有一个来自历史跑车记录：时刻表是按这些参数 + 当前路网算出来的。
 *
 * @param serviceStartSecondOfDay 首班发车时刻（当日秒数）
 * @param serviceEndSecondOfDay 运营结束时刻（相对同一服务日的秒数，可超过一天表示跨零点）：每一班按名义发车时刻算须在此之前跑完；
 *     端点串行、让车把班次往后推时，实际到达与之后的回库可能略晚于它
 * @param headway 兜底发车间隔：交路组没有自己的间隔时用它；每个方向按各自的间隔铺规整子网格，weight 只在同方向多 route 之间切份额
 * @param defaultDwell RouteStop 未配置停站时长时的缺省值
 * @param dutyLimits 车辆交路硬上限
 * @param tripCodePrefix 车次号前缀
 * @param zoneId 发车时刻所用时区
 * @param separation 冲突检查里相邻占用之间的最小间隔（边、道岔、站台）
 * @param strictConflicts 目标 headway 排出来有冲突时：{@code true} 构建失败；{@code false} 回退到最小可行 headway 并警告
 * @param groupIntervals 交路组 → 该组每个方向的发车间隔（秒）；没列出的组用 {@code headway}
 * @param repair 让车修复参数（单处上限、累计上限）
 * @param following 运行时同向跟车的规则：给了就按闭塞时间量快车被卡，否则按占用区间
 * @param recoveryMinDwellSeconds 运行时晚点车途中站最少停多少秒（{@code
 *     timetable.recovery.min-dwell-seconds}）：顺推按下一班的可追回量判可不可吸收 （{@link
 *     ConflictAbsorption.Recovery}）；0 表示不按追回量判，顺推一班也不放过
 * @param maxCancelTrips 严格模式最多取消几班让不掉的班次（{@code --max-cancel}）；0 表示不取消，目标间隔有不可吸收残余就失败； 负数（缺省 {@link
 *     #DEFAULT_MAX_CANCEL_TRIPS}）表示按运营班次的比例定（{@link #maxCancelTripsFor}）
 * @param holdMaxSeconds 运行时早到列车在站台最多被扣多久（{@code timetable.hold-max-seconds} 与调度层硬上限取小）：
 *     表上写进去的多停靠早到等点兑现，不能超过它（{@link #feederHoldLimitSeconds}）；负数取 {@link #DEFAULT_HOLD_MAX_SECONDS}
 * @param schedule 运行计划书：分时段频率与定点班次（{@link ServiceSchedule#NONE} 为全天一个制式）
 */
public record TimetableBuildOptions(
    int serviceStartSecondOfDay,
    int serviceEndSecondOfDay,
    Duration headway,
    Duration defaultDwell,
    VehicleDutyPlanner.Limits dutyLimits,
    String tripCodePrefix,
    ZoneId zoneId,
    Duration separation,
    boolean strictConflicts,
    Map<String, Integer> groupIntervals,
    Repair repair,
    Following following,
    int recoveryMinDwellSeconds,
    int maxCancelTrips,
    int holdMaxSeconds,
    ServiceSchedule schedule) {

  /**
   * 运行时同向跟车的规则，编表按它算闭塞时间（{@link BlockingTimes}）：后车多早要用到一段线路、前车多晚才放出来。
   *
   * <p>每一项都取自运行时同一份配置与出车编组，编表与控车用的是同一把尺子，不是编表自己留的裕量。{@link #NONE} 表示不按闭塞时间算， 快车被卡按占用区间量。
   *
   * @param decelBps2 常用制动减速度（格/秒²），按默认车种
   * @param marginBlocks 授权余量：制动距离之外还要空出的格数，即运行时的 {@code max(following-min-clear-blocks,
   *     following-stop-margin-blocks + movement-authority-caution-margin-blocks)}
   * @param rearGuardEdges 车尾之后多保留的边数（{@code rear-guard-edges}）
   * @param tickSeconds 调度 tick 的秒数（{@code dispatch-tick-interval-ticks} / 20）
   * @param departureGateEdges 停站发车前要先拿到的前方边数（{@code max(lookahead-edges, min-clear-edges)}），
   *     不足授权余量时继续往前要，不在下一停车点截止；零表示发车只按制动距离加余量要
   * @param trainLengthBlocks 各交路的保守车长（格），按出车编组算，与运行时尾部保护量车身的口径一致；没有的交路车长未知
   * @param cbtc 运行时允许移动授权与速度曲线时，才核对可共享的站间边
   * @param softMarginSeconds 软余量（{@code timetable.soft-margin-seconds}）：周期层里闭塞格放出之后再加的缓冲秒数。
   *     闭塞时间里已含运行时的全部硬要求，余量为 0 的车对表上不撞，但前车稍一晚点后车就要刹车等信号；缓冲让周期层把前后车在同一闭塞分区上 隔开这么多秒。只加在周期层，预订表与终判仍按 0
   *     秒判冲突；编表按 b、⌈b/2⌉ 降档试，每档与不加缓冲的表逐项比过才采用（{@code TimetableBuilder#softMarginWorse}：车数、间隔、冲突、
   *     让车、运营车现场等待与班距不能更差，首末班边缘的取消至多多 1 班、交路至多多 1 条）。0 表示不加
   */
  public record Following(
      double decelBps2,
      double marginBlocks,
      int rearGuardEdges,
      double tickSeconds,
      int departureGateEdges,
      Map<UUID, Long> trainLengthBlocks,
      int softMarginSeconds,
      boolean cbtc) {

    /** 命令与离线回放共用运行时的制动、授权余量、发车前瞻与 CBTC 开关。车长由编表时的编组补齐。 */
    public static Following fromConfig(ConfigManager.ConfigView config) {
      if (config == null) {
        return Following.NONE;
      }
      ConfigManager.RuntimeSettings runtime = config.runtimeSettings();
      double margin =
          Math.max(
              runtime.followingMinClearBlocks(),
              runtime.followingStopMarginBlocks() + runtime.movementAuthorityCautionMarginBlocks());
      // 后车在信号与移动授权前按常用制动刹停（不乘自动运行的舒适比例），闭塞时间按它算。
      ConfigManager.TrainConfigSettings trains = config.trainConfigSettings();
      return new Following(
          trains.forType(trains.defaultTrainType()).decelBps2(),
          margin,
          runtime.rearGuardEdges(),
          runtime.dispatchTickIntervalTicks() / 20.0D,
          Math.max(runtime.lookaheadEdges(), runtime.minClearEdges()),
          Map.of(),
          config.timetableSettings().softMarginSeconds(),
          runtime.supportsCbtc());
    }

    /** 不按闭塞时间算。 */
    public static final Following NONE = new Following(0.0D, 0.0D, 0, 0.0D, Map.of());

    /** 发车只按制动距离加余量要（不另设发车门控），不加软余量。 */
    public Following(
        double decelBps2,
        double marginBlocks,
        int rearGuardEdges,
        double tickSeconds,
        Map<UUID, Long> trainLengthBlocks) {
      this(decelBps2, marginBlocks, rearGuardEdges, tickSeconds, 0, trainLengthBlocks);
    }

    /** 不加软余量。 */
    public Following(
        double decelBps2,
        double marginBlocks,
        int rearGuardEdges,
        double tickSeconds,
        int departureGateEdges,
        Map<UUID, Long> trainLengthBlocks) {
      this(
          decelBps2,
          marginBlocks,
          rearGuardEdges,
          tickSeconds,
          departureGateEdges,
          trainLengthBlocks,
          0,
          false);
    }

    public Following {
      boolean valid =
          Double.isFinite(decelBps2)
              && decelBps2 > 0.0D
              && Double.isFinite(marginBlocks)
              && marginBlocks >= 0.0D
              && rearGuardEdges >= 0
              && Double.isFinite(tickSeconds)
              && tickSeconds >= 0.0D;
      if (!valid) {
        decelBps2 = 0.0D;
        marginBlocks = 0.0D;
        rearGuardEdges = 0;
        tickSeconds = 0.0D;
      }
      cbtc = valid && cbtc;
      departureGateEdges = valid ? Math.max(0, departureGateEdges) : 0;
      // 不按闭塞时间算时没有闭塞格，软余量无处可加。
      softMarginSeconds = valid ? Math.max(0, softMarginSeconds) : 0;
      Map<UUID, Long> lengths = new HashMap<>();
      if (valid && trainLengthBlocks != null) {
        trainLengthBlocks.forEach(
            (route, length) -> {
              if (route != null && length != null && length > 0L) {
                lengths.put(route, length);
              }
            });
      }
      trainLengthBlocks = Map.copyOf(lengths);
    }

    /** 是否按闭塞时间算。 */
    public boolean enabled() {
      return decelBps2 > 0.0D;
    }

    /** 这条交路的保守车长；出车编组读不到时为空，前车何时放出线路就算不出来。 */
    public OptionalLong trainLength(UUID routeId) {
      Long length = routeId == null ? null : trainLengthBlocks.get(routeId);
      return length == null ? OptionalLong.empty() : OptionalLong.of(length);
    }

    /** 换一组车长，其它规则不变。 */
    public Following withTrainLengths(Map<UUID, Long> lengths) {
      return new Following(
          decelBps2,
          marginBlocks,
          rearGuardEdges,
          tickSeconds,
          departureGateEdges,
          lengths,
          softMarginSeconds,
          cbtc);
    }

    /** 换一个软余量，其它规则不变。 */
    public Following withSoftMargin(int seconds) {
      return new Following(
          decelBps2,
          marginBlocks,
          rearGuardEdges,
          tickSeconds,
          departureGateEdges,
          trainLengthBlocks,
          seconds,
          cbtc);
    }

    /** 实际生效的软余量：不按闭塞时间算时为 0。 */
    public int softMargin() {
      return enabled() ? softMarginSeconds : 0;
    }
  }

  /**
   * 让车修复参数。
   *
   * @param maxWait 单处让车上限；零关闭修复。默认 300 s，上限 1800 s
   * @param tolerance 同一班累计让车上限，超过即截断交路；对应运行时的 assign-tolerance，且不小于 {@code maxWait}
   */
  public record Repair(Duration maxWait, Duration tolerance) {

    /**
     * 默认单处让车上限，与 {@code timetable.assign-tolerance-seconds} 的默认值一致。
     *
     * <p>不以 {@code timetable.hold-max-seconds} 封顶，否则是把两种等待混为一谈：{@code hold-max}
     * 约束的是<b>早到的车在站台被扣多久</b>（超了就 {@code HOLD_SKIPPED} 放行）， 而车在资源前排队等待由占用队列做，运行时无界。表上写 300 s
     * 的让车，运行时的行为是"站台扣一段 + 资源前等一段"， 车次绑定按表定时刻 ± tolerance 判偏差，仍然绑得上。
     */
    public static final int DEFAULT_MAX_WAIT_SECONDS = 300;

    /** 单处让车的上限：运行时唯一可能销毁一辆等待列车的阈值（{@code stuck-cleanup-passenger-threshold-seconds}）。 */
    public static final int MAX_WAIT_CEILING_SECONDS = 1800;

    /** 默认累计上限，与 {@code timetable.assign-tolerance-seconds} 的默认值一致。 */
    public static final int DEFAULT_TOLERANCE_SECONDS = 300;

    public Repair {
      maxWait =
          maxWait == null || maxWait.isNegative()
              ? Duration.ofSeconds(DEFAULT_MAX_WAIT_SECONDS)
              : maxWait;
      if (maxWait.toSeconds() > MAX_WAIT_CEILING_SECONDS) {
        maxWait = Duration.ofSeconds(MAX_WAIT_CEILING_SECONDS);
      }
      tolerance =
          tolerance == null || tolerance.isNegative()
              ? Duration.ofSeconds(DEFAULT_TOLERANCE_SECONDS)
              : tolerance;
      if (tolerance.compareTo(maxWait) < 0) {
        // 累计上限小于单步上限时，第一处让车就会把交路截断——那不是"容差"，是配置写错了。
        tolerance = maxWait;
      }
    }

    public static Repair defaults() {
      return new Repair(
          Duration.ofSeconds(DEFAULT_MAX_WAIT_SECONDS),
          Duration.ofSeconds(DEFAULT_TOLERANCE_SECONDS));
    }

    /** 关闭修复：冲突原样上报。 */
    public static Repair none() {
      return new Repair(Duration.ZERO, Duration.ofSeconds(DEFAULT_TOLERANCE_SECONDS));
    }

    public int maxWaitSeconds() {
      return (int) Math.min(Integer.MAX_VALUE, maxWait.toSeconds());
    }

    public int toleranceSeconds() {
      return (int) Math.min(Integer.MAX_VALUE, tolerance.toSeconds());
    }
  }

  /** 默认首班 05:00。 */
  public static final int DEFAULT_SERVICE_START = 5 * 3600;

  /** 默认运营结束 23:00（末班须在此之前跑完）。 */
  public static final int DEFAULT_SERVICE_END = 23 * 3600;

  /** 默认基准间隔 5 分钟。 */
  public static final int DEFAULT_HEADWAY_SECONDS = 300;

  /** 默认停站，与运行时停车没配 dwell 时的缺省是同一个值（见 {@link RouteStop#DEFAULT_DWELL_SECONDS}）。 */
  public static final int DEFAULT_DWELL_SECONDS = RouteStop.DEFAULT_DWELL_SECONDS;

  /** 单次构建允许的最大班次数，防止把 headway 写成 1 秒时生成一张无法使用的表。 */
  public static final int MAX_TRIPS = 5000;

  /**
   * 默认相邻占用间隔 15 秒。
   *
   * <p>运行时的 {@code HeadwayRule} 是零，真调度器按授权窗口与制动距离放行——这是移动闭塞的形态，不是固定闭塞。
   * 所以这个数只是编表模型自己留的裕量，让表定时分不至于把两趟车贴在一起。
   *
   * <p>30 秒过于保守：繁忙的进站单线上每次通过的实际占用平均只有 5 秒左右，30 秒裕量会占到这条单线利用率的大部分； 取 15 秒时同一路网在更密的间隔下也排得出来。
   *
   * <p>再往下压反而变差（10 秒时又会冒出不可吸收冲突）：{@code separation} 同时被让车修复用来 算延后量（{@code wait = 前车离开 + separation
   * − 后车进入}），余量太小则每次挪得太少、修不彻底。 要继续压先把这两个角色拆开。
   */
  public static final int DEFAULT_SEPARATION_SECONDS = 15;

  /**
   * {@code --max-cancel} 的缺省值：不给绝对班数，按运营班次的 {@value #DEFAULT_MAX_CANCEL_PERCENT}% 定（{@link
   * #maxCancelTripsFor}）。
   *
   * <p>取消的代价按比例看：一整天几百、几千班里取消百分之一，乘客几乎感觉不到，换来的是目标间隔不放宽；再多就说明目标间隔本身排不开， 该放宽或改结构，而不是成片取消。
   * 写成绝对班数时，班次少的线路一取消就是一大截，班次多的线路又几乎不让取消，所以缺省随班次数伸缩；{@code --max-cancel N} 仍可给绝对值。
   */
  public static final int DEFAULT_MAX_CANCEL_TRIPS = -1;

  /** 缺省的取消上限占运营班次的百分比；至少 1 班。 */
  public static final int DEFAULT_MAX_CANCEL_PERCENT = 1;

  /** 不给 {@code holdMaxSeconds} 时的运行时扣车上限：与 {@code timetable.hold-max-seconds} 的默认值相同。 */
  public static final int DEFAULT_HOLD_MAX_SECONDS = 120;

  public TimetableBuildOptions {
    schedule = schedule == null ? ServiceSchedule.NONE : schedule;
    if (serviceStartSecondOfDay < 0 || serviceStartSecondOfDay >= TimetableTrip.SECONDS_PER_DAY) {
      throw new IllegalArgumentException("serviceStartSecondOfDay 超出一天范围");
    }
    if (serviceEndSecondOfDay < serviceStartSecondOfDay) {
      throw new IllegalArgumentException("末班时刻不能早于首班时刻");
    }
    headway =
        headway == null || headway.isZero() || headway.isNegative()
            ? Duration.ofSeconds(DEFAULT_HEADWAY_SECONDS)
            : headway;
    defaultDwell =
        defaultDwell == null || defaultDwell.isNegative()
            ? Duration.ofSeconds(DEFAULT_DWELL_SECONDS)
            : defaultDwell;
    dutyLimits = dutyLimits == null ? VehicleDutyPlanner.Limits.defaults() : dutyLimits;
    tripCodePrefix =
        tripCodePrefix == null || tripCodePrefix.isBlank() ? "" : tripCodePrefix.trim();
    zoneId = Objects.requireNonNullElse(zoneId, ZoneId.systemDefault());
    separation =
        separation == null || separation.isNegative()
            ? Duration.ofSeconds(DEFAULT_SEPARATION_SECONDS)
            : separation;
    Map<String, Integer> intervals = new TreeMap<>();
    if (groupIntervals != null) {
      groupIntervals.forEach(
          (group, seconds) -> {
            if (group != null && !group.isBlank() && seconds != null && seconds > 0) {
              intervals.put(group, seconds);
            }
          });
    }
    groupIntervals = Collections.unmodifiableMap(intervals);
    dutyLimits = dutyLimits.withIntervalIdle(intervalIdleSeconds(headway, intervals, schedule));
    repair = repair == null ? Repair.defaults() : repair;
    following = following == null ? Following.NONE : following;
    recoveryMinDwellSeconds = Math.max(0, recoveryMinDwellSeconds);
    maxCancelTrips = maxCancelTrips < 0 ? DEFAULT_MAX_CANCEL_TRIPS : maxCancelTrips;
    holdMaxSeconds = holdMaxSeconds < 0 ? DEFAULT_HOLD_MAX_SECONDS : holdMaxSeconds;
  }

  /**
   * 按发车间隔折出的等第一班上限：最长的间隔再加半个（{@link VehicleDutyPlanner.Limits#firstSlotIdleSeconds}）。
   *
   * <p>车接本方向下一班最多等一个间隔；让车与均摊会把班次挪后一截，多留半个间隔，免得挪过的那几班又被拆成回库再出库。 间隔取兜底、按组与计划书各时段里最长的一个。
   */
  static int intervalIdleSeconds(
      Duration headway, Map<String, Integer> intervals, ServiceSchedule schedule) {
    long longest = Math.max(1L, headway.toSeconds());
    for (int seconds : intervals.values()) {
      longest = Math.max(longest, seconds);
    }
    for (List<Band> bands : schedule.bandsByGroup().values()) {
      for (Band band : bands) {
        longest = Math.max(longest, band.intervalSeconds());
      }
    }
    return (int) Math.min(Integer.MAX_VALUE, longest + longest / 2);
  }

  /**
   * 周期层在途中车站最多多停几秒：运行时扣车上限的一半。
   *
   * <p>多停写进表里，运行时靠"早到等点"兑现，受 {@link #holdMaxSeconds} 封顶；同一处扣车还要吸收这辆车本来的早到，
   * 所以只拿一半写进表，保证表上的每一次多停运行时都真的会扣。 运行时不扣车（上限 0）时不多停。
   */
  public int feederHoldLimitSeconds() {
    return holdMaxSeconds / 2;
  }

  /** 没有运行计划书的构造：全天一个制式。 */
  public TimetableBuildOptions(
      int serviceStartSecondOfDay,
      int serviceEndSecondOfDay,
      Duration headway,
      Duration defaultDwell,
      VehicleDutyPlanner.Limits dutyLimits,
      String tripCodePrefix,
      ZoneId zoneId,
      Duration separation,
      boolean strictConflicts,
      Map<String, Integer> groupIntervals,
      Repair repair,
      Following following,
      int recoveryMinDwellSeconds,
      int maxCancelTrips,
      int holdMaxSeconds) {
    this(
        serviceStartSecondOfDay,
        serviceEndSecondOfDay,
        headway,
        defaultDwell,
        dutyLimits,
        tripCodePrefix,
        zoneId,
        separation,
        strictConflicts,
        groupIntervals,
        repair,
        following,
        recoveryMinDwellSeconds,
        maxCancelTrips,
        holdMaxSeconds,
        ServiceSchedule.NONE);
  }

  /** 换运行计划书，其余不变。 */
  public TimetableBuildOptions withSchedule(ServiceSchedule next) {
    return new TimetableBuildOptions(
        serviceStartSecondOfDay,
        serviceEndSecondOfDay,
        headway,
        defaultDwell,
        dutyLimits,
        tripCodePrefix,
        zoneId,
        separation,
        strictConflicts,
        groupIntervals,
        repair,
        following,
        recoveryMinDwellSeconds,
        maxCancelTrips,
        holdMaxSeconds,
        next);
  }

  /** 换运行时扣车上限，其余不变。 */
  public TimetableBuildOptions withHoldMax(int seconds) {
    return new TimetableBuildOptions(
        serviceStartSecondOfDay,
        serviceEndSecondOfDay,
        headway,
        defaultDwell,
        dutyLimits,
        tripCodePrefix,
        zoneId,
        separation,
        strictConflicts,
        groupIntervals,
        repair,
        following,
        recoveryMinDwellSeconds,
        maxCancelTrips,
        seconds,
        schedule);
  }

  /** 取消上限是不是按运营班次的比例定（没给 {@code --max-cancel}）。 */
  public boolean maxCancelByShare() {
    return maxCancelTrips < 0;
  }

  /**
   * 严格模式这一次最多取消几班。
   *
   * @param operatingTrips 目标间隔下排出的运营班次数（不含出入库走行）
   * @return 给了 {@code --max-cancel} 时就是它；没给时取运营班次的 {@value #DEFAULT_MAX_CANCEL_PERCENT}%（向下取整），至少 1
   *     班
   */
  public int maxCancelTripsFor(int operatingTrips) {
    if (!maxCancelByShare()) {
      return maxCancelTrips;
    }
    return Math.max(1, Math.max(0, operatingTrips) * DEFAULT_MAX_CANCEL_PERCENT / 100);
  }

  /** 不按追回量判、严格模式不取消班次的构造（命令层另用 {@link #withRecoveryMinDwell} 与 {@link #withMaxCancelTrips} 补上）。 */
  public TimetableBuildOptions(
      int serviceStartSecondOfDay,
      int serviceEndSecondOfDay,
      Duration headway,
      Duration defaultDwell,
      VehicleDutyPlanner.Limits dutyLimits,
      String tripCodePrefix,
      ZoneId zoneId,
      Duration separation,
      boolean strictConflicts,
      Map<String, Integer> groupIntervals,
      Repair repair,
      Following following) {
    this(
        serviceStartSecondOfDay,
        serviceEndSecondOfDay,
        headway,
        defaultDwell,
        dutyLimits,
        tripCodePrefix,
        zoneId,
        separation,
        strictConflicts,
        groupIntervals,
        repair,
        following,
        0,
        0,
        DEFAULT_HOLD_MAX_SECONDS);
  }

  /** 不按闭塞时间算的构造：快车被卡按占用区间量。 */
  public TimetableBuildOptions(
      int serviceStartSecondOfDay,
      int serviceEndSecondOfDay,
      Duration headway,
      Duration defaultDwell,
      VehicleDutyPlanner.Limits dutyLimits,
      String tripCodePrefix,
      ZoneId zoneId,
      Duration separation,
      boolean strictConflicts,
      Map<String, Integer> groupIntervals,
      Repair repair) {
    this(
        serviceStartSecondOfDay,
        serviceEndSecondOfDay,
        headway,
        defaultDwell,
        dutyLimits,
        tripCodePrefix,
        zoneId,
        separation,
        strictConflicts,
        groupIntervals,
        repair,
        Following.NONE);
  }

  /** 没有让车参数的构造：默认 60 s / 300 s。 */
  public TimetableBuildOptions(
      int serviceStartSecondOfDay,
      int serviceEndSecondOfDay,
      Duration headway,
      Duration defaultDwell,
      VehicleDutyPlanner.Limits dutyLimits,
      String tripCodePrefix,
      ZoneId zoneId,
      Duration separation,
      boolean strictConflicts,
      Map<String, Integer> groupIntervals) {
    this(
        serviceStartSecondOfDay,
        serviceEndSecondOfDay,
        headway,
        defaultDwell,
        dutyLimits,
        tripCodePrefix,
        zoneId,
        separation,
        strictConflicts,
        groupIntervals,
        Repair.defaults());
  }

  /** 没有按组间隔的构造：所有组都用兜底间隔。 */
  public TimetableBuildOptions(
      int serviceStartSecondOfDay,
      int serviceEndSecondOfDay,
      Duration headway,
      Duration defaultDwell,
      VehicleDutyPlanner.Limits dutyLimits,
      String tripCodePrefix,
      ZoneId zoneId,
      Duration separation,
      boolean strictConflicts) {
    this(
        serviceStartSecondOfDay,
        serviceEndSecondOfDay,
        headway,
        defaultDwell,
        dutyLimits,
        tripCodePrefix,
        zoneId,
        separation,
        strictConflicts,
        Map.of());
  }

  /** 某个组的间隔：配了用配的，没配用兜底。 */
  public int intervalFor(String group) {
    Integer configured = group == null ? null : groupIntervals.get(group);
    return configured != null ? configured : (int) Math.max(1L, headway.toSeconds());
  }

  /** 不带冲突检查参数的构造：默认间隔、有冲突时回退而不是失败。 */
  public TimetableBuildOptions(
      int serviceStartSecondOfDay,
      int serviceEndSecondOfDay,
      Duration headway,
      Duration defaultDwell,
      VehicleDutyPlanner.Limits dutyLimits,
      String tripCodePrefix,
      ZoneId zoneId) {
    this(
        serviceStartSecondOfDay,
        serviceEndSecondOfDay,
        headway,
        defaultDwell,
        dutyLimits,
        tripCodePrefix,
        zoneId,
        Duration.ofSeconds(DEFAULT_SEPARATION_SECONDS),
        false);
  }

  /** 默认参数。 */
  public static TimetableBuildOptions defaults(ZoneId zoneId) {
    return new TimetableBuildOptions(
        DEFAULT_SERVICE_START,
        DEFAULT_SERVICE_END,
        Duration.ofSeconds(DEFAULT_HEADWAY_SECONDS),
        Duration.ofSeconds(DEFAULT_DWELL_SECONDS),
        VehicleDutyPlanner.Limits.defaults(),
        "",
        zoneId);
  }

  /** 换一个兜底 headway、清掉按组间隔，其余不变。 */
  public TimetableBuildOptions withHeadway(Duration nextHeadway) {
    return withIntervals(nextHeadway, Map.of());
  }

  /** 换兜底间隔与按组间隔，其余不变。搜索放宽时按同一比例改这两样。 */
  public TimetableBuildOptions withIntervals(Duration nextHeadway, Map<String, Integer> intervals) {
    return new TimetableBuildOptions(
        serviceStartSecondOfDay,
        serviceEndSecondOfDay,
        nextHeadway,
        defaultDwell,
        dutyLimits,
        tripCodePrefix,
        zoneId,
        separation,
        strictConflicts,
        intervals,
        repair,
        following,
        recoveryMinDwellSeconds,
        maxCancelTrips,
        holdMaxSeconds,
        schedule);
  }

  /** 换让车参数，其余不变。 */
  public TimetableBuildOptions withRepair(Repair nextRepair) {
    return new TimetableBuildOptions(
        serviceStartSecondOfDay,
        serviceEndSecondOfDay,
        headway,
        defaultDwell,
        dutyLimits,
        tripCodePrefix,
        zoneId,
        separation,
        strictConflicts,
        groupIntervals,
        nextRepair,
        following,
        recoveryMinDwellSeconds,
        maxCancelTrips,
        holdMaxSeconds,
        schedule);
  }

  /** 换一个间隔裕量，其余不变。 */
  public TimetableBuildOptions withSeparation(Duration nextSeparation) {
    return new TimetableBuildOptions(
        serviceStartSecondOfDay,
        serviceEndSecondOfDay,
        headway,
        defaultDwell,
        dutyLimits,
        tripCodePrefix,
        zoneId,
        nextSeparation,
        strictConflicts,
        groupIntervals,
        repair,
        following,
        recoveryMinDwellSeconds,
        maxCancelTrips,
        holdMaxSeconds,
        schedule);
  }

  /** 换一组跟车规则，其余不变。 */
  public TimetableBuildOptions withFollowing(Following nextFollowing) {
    return new TimetableBuildOptions(
        serviceStartSecondOfDay,
        serviceEndSecondOfDay,
        headway,
        defaultDwell,
        dutyLimits,
        tripCodePrefix,
        zoneId,
        separation,
        strictConflicts,
        groupIntervals,
        repair,
        nextFollowing,
        recoveryMinDwellSeconds,
        maxCancelTrips,
        holdMaxSeconds,
        schedule);
  }

  /** 换运行时的最短停站（顺推按可追回量判），其余不变。 */
  public TimetableBuildOptions withRecoveryMinDwell(int seconds) {
    return new TimetableBuildOptions(
        serviceStartSecondOfDay,
        serviceEndSecondOfDay,
        headway,
        defaultDwell,
        dutyLimits,
        tripCodePrefix,
        zoneId,
        separation,
        strictConflicts,
        groupIntervals,
        repair,
        following,
        seconds,
        maxCancelTrips,
        holdMaxSeconds,
        schedule);
  }

  /** 换严格模式的取消上限，其余不变。 */
  public TimetableBuildOptions withMaxCancelTrips(int trips) {
    return new TimetableBuildOptions(
        serviceStartSecondOfDay,
        serviceEndSecondOfDay,
        headway,
        defaultDwell,
        dutyLimits,
        tripCodePrefix,
        zoneId,
        separation,
        strictConflicts,
        groupIntervals,
        repair,
        following,
        recoveryMinDwellSeconds,
        trips,
        holdMaxSeconds,
        schedule);
  }

  /** 计划窗口长度（秒）：首班发车到运营结束。 */
  public int horizonSeconds() {
    return serviceEndSecondOfDay - serviceStartSecondOfDay;
  }

  /**
   * 换一张折返时间表，其余不变。
   *
   * <p>命令层只知道用户有没有传 {@code --turnaround}；各 route 终到站的 dwell 要等 builder 拿到停靠配置才算得出来。 于是 builder 在
   * {@code prepare} 之后用本方法把表补上——显式覆盖（{@link TurnaroundTable#fixed}）时不动。
   *
   * @param turnarounds 折返时间表
   */
  public TimetableBuildOptions withTurnaround(TurnaroundTable turnarounds) {
    if (turnarounds == null || dutyLimits.turnaround().equals(turnarounds)) {
      return this;
    }
    return new TimetableBuildOptions(
        serviceStartSecondOfDay,
        serviceEndSecondOfDay,
        headway,
        defaultDwell,
        // 闲置上限与按组的班次上限必须原样带过去：三参构造会把它们重置成默认值，--max-idle 与组配置就白传了。
        dutyLimits.withTurnaround(turnarounds),
        tripCodePrefix,
        zoneId,
        separation,
        strictConflicts,
        groupIntervals,
        repair,
        following,
        recoveryMinDwellSeconds,
        maxCancelTrips,
        holdMaxSeconds,
        schedule);
  }

  /**
   * 计划窗口内的发车时隙数量。
   *
   * <p>含首班与末班两端，因此是 {@code horizon / headway + 1}；上限由 {@link #MAX_TRIPS} 夹住。
   */
  public int slotCount() {
    long headwaySeconds = Math.max(1L, headway.toSeconds());
    long slots = horizonSeconds() / headwaySeconds + 1L;
    return (int) Math.max(0L, Math.min(MAX_TRIPS, slots));
  }
}
