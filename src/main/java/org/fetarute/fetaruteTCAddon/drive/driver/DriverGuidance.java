package org.fetarute.fetaruteTCAddon.drive.driver;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import org.fetarute.fetaruteTCAddon.dispatcher.eta.model.SpeedCeiling;
import org.fetarute.fetaruteTCAddon.dispatcher.eta.model.SpeedCurve;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverDirective;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverSignalPreview;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SectionIndication;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SignalLookahead;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;

/**
 * 驾驶调度列车时的行车引导：前方最要紧的目标（停车信号的授权末端、车站停车点、限速降低处）、离它多远、建议速度，以及该不该开始制动。
 *
 * <p>对每个候选目标，按编表运行曲线同一条 S 形制动（{@link SpeedCeiling#brakingLimitBps}）反推此刻最高能跑多快，减速度取本车此刻能发挥的常用全制动乘
 * {@link DriverGuidanceConfig#adviceBrakeFraction()}，并扣掉制动力爬升期间走过的距离；反推出来最低的那个就是要显示的目标。
 * 基础建议速度取调度目标速度、容许速度与这个反推速度中最小的一个。短暂放行可进一步限制提速建议。比例留出的那部分制动力给驾驶员修正反应迟滞—— 逐 tick 模拟验证过（{@code
 * ManualDrivingAchievabilityTest}）：照着开能停准，且不比编表慢。车速超出基础建议速度一个容差、且起作用的是前方目标
 * （不是此刻的限速）时，提示开始制动；降回建议速度以下才解除。
 *
 * <p>本类不依赖服务器对象。
 */
public final class DriverGuidance {

  /** 目标种类。 */
  public enum TargetKind {
    /** 引导范围内没有要减速的目标。 */
    CLEAR,
    /** 前方限速降低。 */
    SPEED_LIMIT,
    /** 前瞻风险预计进入常规窗口，距下一节点。 */
    CAUTION,
    /** 已越过预计变灯点，等本轮巡检更新距离。只用于 Boss 栏。 */
    CAUTION_PENDING,
    /** 黄灯已生效，显示实际限速。只用于 Boss 栏。 */
    CAUTION_ACTIVE,
    /** 只知道前方风险入口，无法确定变灯点。 */
    RISK,
    /** 黄灯下已测到前方阻塞，按可能停车给出惰行或制动建议，尚未收到停车许可。 */
    STOP_RISK,
    /** 前方车站停车点。 */
    STATION,
    /** 停车信号的授权末端。 */
    STOP_SIGNAL,
    /** 到前车保守尾界之前的跟驰界限。 */
    MOVING_LIMIT,
    /** 未建立或已失去共享监督。 */
    SECTION_LOCKED
  }

  /**
   * 目标。
   *
   * @param kind 种类
   * @param distanceBlocks 离目标多远（格），畅通时仅下一信号保留距已授权下一边的距离
   * @param endSpeedBps 到目标处的速度上限：停车为 0，限速为该处限速，{@link TargetKind#CLEAR} 时为此刻容许速度
   */
  public record Target(TargetKind kind, double distanceBlocks, double endSpeedBps) {}

  /**
   * 一次评估的输入。距离都从车头（车站停车点按站台的对准部位）量起，越过为负。
   *
   * @param speedBps 当前车速
   * @param stopped 是否已停稳
   * @param requestedBps 调度的目标速度（已含晚点追赶等）；没有时为无穷大
   * @param permittedBps 此刻的容许速度
   * @param stopSignalBlocks 停车信号下还能走多远；不是停车信号或没有距离时为非有限值
   * @param stationBlocks 前方停车点还有多远；没有停车点时为 {@code NaN}
   * @param edges 前方限速边（距离从收到指令时的车头量起）
   * @param travelledBlocks 收到指令后又走了多远
   * @param serviceDecelBps2 常用全制动的减速度
   * @param reactionSeconds 制动力爬升到位的时间
   * @param stopMarginBlocks 停车信号前留出的余量
   * @param wasAdvising 上一次评估是否在提示开始制动
   */
  public record Input(
      double speedBps,
      boolean stopped,
      double requestedBps,
      double permittedBps,
      double stopSignalBlocks,
      double stationBlocks,
      List<SignalLookahead.EdgeSpeedConstraint> edges,
      double travelledBlocks,
      double serviceDecelBps2,
      double reactionSeconds,
      double stopMarginBlocks,
      boolean wasAdvising) {

    public Input {
      edges = edges == null ? List.of() : List.copyOf(edges);
    }
  }

  /** 给人工司机的操作提示。提前控速和惰行都属于准备阶段，不触发自动制动。 */
  public enum Action {
    RUN,
    PREPARE,
    HOLD,
    COAST,
    BRAKE
  }

  /**
   * 评估结果。
   *
   * @param target 要显示的目标
   * @param suggestedBps 建议速度
   * @param action 当前行车建议，只有到达原制动曲线才会提示开始制动
   * @param nextSignal 同一轮前瞻确认的下一信号。侧栏显示最近的限制，Boss 栏独立选择当前最需要制动的目标
   * @param additionalStopRisk 更早需要处理的限速占用主提示时，保留经过定位的停车风险
   */
  public record Advice(
      Target target,
      double suggestedBps,
      Action action,
      Optional<Target> nextSignal,
      boolean additionalStopRisk) {
    public Advice(Target target, double suggestedBps, Action action, Optional<Target> nextSignal) {
      this(target, suggestedBps, action, nextSignal, false);
    }

    /** 进入制动阶段后，沿用原有的速度容差和解除条件。 */
    public boolean brake() {
      return action == Action.BRAKE;
    }

    /** 各类准备提示共用同一个音效边沿。 */
    public boolean prepare() {
      return action == Action.PREPARE || action == Action.HOLD || action == Action.COAST;
    }

    /** 目标离车头的距离占引导范围的比例（Boss 栏进度）：越近越短，没有目标时为满格。 */
    public double progress(double rangeBlocks) {
      if (target.kind() == TargetKind.CLEAR || !(rangeBlocks > 0.0)) {
        return 1.0;
      }
      return Math.max(0.0, Math.min(1.0, target.distanceBlocks() / rangeBlocks));
    }

    /** 只在没有其他目标时补充黄灯状态。侧栏仍然只报告实际获证的下一信号，防护与建议速度不变。 */
    public Advice withCautionStatus(DriverDirective directive, DriverSignalPreview preview) {
      if (target.kind() != TargetKind.CLEAR || nextSignal.isPresent() || !directive.allowLaunch()) {
        return this;
      }
      if (directive.aspect() == SignalAspect.CAUTION
          || directive.aspect() == SignalAspect.PROCEED_WITH_CAUTION) {
        double limit = Math.min(target.endSpeedBps(), directive.permittedBps());
        return new Advice(
            new Target(TargetKind.CAUTION_ACTIVE, Double.NaN, limit),
            suggestedBps,
            Action.RUN,
            nextSignal);
      }
      var pending = preview.pendingCautionBps(directive);
      return pending.isPresent()
          ? new Advice(
              new Target(TargetKind.CAUTION_PENDING, Double.NaN, pending.getAsDouble()),
              suggestedBps,
              Action.PREPARE,
              nextSignal)
          : this;
    }
  }

  /**
   * 一个驾驶链路的建议速度恢复过程。前车刚挪动时，等一秒再上调，随后只按本车在两次 HUD 之间的牵引能力放宽。
   * 仅保存速度和时刻，不缓存前方位置、许可或列车身份。更低的建议、停车和制动提示始终立即生效。
   */
  static final class Recovery {
    private static final int TICKS_PER_SECOND = 20;
    private double ceilingBps = Double.POSITIVE_INFINITY;
    private long resumeTick;

    void reset() {
      ceilingBps = Double.POSITIVE_INFINITY;
    }

    Advice apply(Advice advice, double speed, long tick, DriverSignalPreview preview) {
      TargetKind kind = advice.target().kind();
      if (kind == TargetKind.STOP_SIGNAL
          || kind == TargetKind.SECTION_LOCKED
          || !(speed > MOVING_BPS)
          || !(advice.suggestedBps() > 0)
          || (kind == TargetKind.STATION && (advice.prepare() || advice.brake()))) {
        reset();
        return advice;
      }
      if (advice.action() == Action.HOLD
          || kind == TargetKind.CAUTION_ACTIVE
          || kind == TargetKind.CAUTION_PENDING) {
        ceilingBps =
            kind == TargetKind.CAUTION_PENDING
                ? Math.min(advice.suggestedBps(), advice.target().endSpeedBps())
                : advice.suggestedBps();
        resumeTick = tick + TICKS_PER_SECOND;
        return advice;
      }
      if (advice.action() == Action.COAST || advice.brake()) {
        // 已经在惰行或制动时，即使许可放宽，也不跟着实速或新制动曲线抬高建议。
        resumeTick = tick + TICKS_PER_SECOND;
      } else if (!Double.isFinite(ceilingBps)) {
        return advice;
      } else if (tick > resumeTick) {
        double start = Math.max(speed, ceilingBps);
        double reachable =
            preview.reachableSpeedBps(start, (tick - resumeTick) / (double) TICKS_PER_SECOND);
        resumeTick = tick;
        // 未配置牵引参数或已达极速时，不能无限期保留旧建议。
        if (!(reachable > start) || reachable >= advice.suggestedBps()) {
          reset();
          return advice;
        }
        ceilingBps = reachable;
      }
      ceilingBps = Math.min(ceilingBps, advice.suggestedBps());
      return advice.suggestedBps() <= ceilingBps
          ? advice
          : new Advice(
              advice.target(),
              ceilingBps,
              advice.action(),
              advice.nextSignal(),
              advice.additionalStopRisk());
    }
  }

  /** 低于它（格/秒）算没在动，不提示制动。 */
  private static final double MOVING_BPS = 0.3;

  private DriverGuidance() {}

  /** 评估。 */
  public static Advice evaluate(Input in, DriverGuidanceConfig config) {
    return evaluate(in, config, Optional.empty(), 0);
  }

  /**
   * 一次遍历已有速度包络，顺带选出下一限速点。共享本帧的车头里程，不向调度发出查询。
   *
   * @param leadSeconds 给司机观察、判断、操作预留的时间。车辆制动建立时间由输入单独提供。
   */
  public static Advice evaluate(
      Input in,
      DriverGuidanceConfig config,
      Optional<DriverSignalPreview.Indication> preview,
      double leadSeconds) {
    return evaluate(in, config, preview, leadSeconds, Optional.empty());
  }

  /** 跟驰距离已经从车头量起，与停车、线路限速及站台引导共同择严。 */
  public static Advice evaluate(
      Input in,
      DriverGuidanceConfig config,
      Optional<DriverSignalPreview.Indication> preview,
      double leadSeconds,
      Optional<SectionIndication> section) {
    return evaluate(in, config, preview, leadSeconds, section, in.speedBps());
  }

  /**
   * 按反应期末可达车速判断准备和控速时机。正式制动提示仍按当前速度与原始曲线计算。
   *
   * @param reachableBps 司机持续牵引到反应窗口结束时可能达到的速度（格/秒）
   */
  public static Advice evaluate(
      Input in,
      DriverGuidanceConfig config,
      Optional<DriverSignalPreview.Indication> preview,
      double leadSeconds,
      Optional<SectionIndication> section,
      double reachableBps) {
    return evaluate(
        in, config, preview, leadSeconds, section, reachableBps, OptionalDouble.empty());
  }

  /** 同一前瞻里既有变灯点又有已定位的阻塞时，对两个终速分别反推，侧栏仍报告下一信号。 */
  public static Advice evaluate(
      Input in,
      DriverGuidanceConfig config,
      Optional<DriverSignalPreview.Indication> preview,
      double leadSeconds,
      Optional<SectionIndication> section,
      double reachableBps,
      OptionalDouble possibleStopBlocks) {
    if (section.filter(SectionIndication::locked).isPresent()) {
      return new Advice(
          new Target(TargetKind.SECTION_LOCKED, 0, 0), 0, Action.RUN, Optional.empty());
    }
    Objects.requireNonNull(in, "in");
    Objects.requireNonNull(config, "config");
    // 停稳后先看能否起步。停车曲线的正值只适用于仍在接近授权末端的列车。
    if (in.stopped()) {
      var limit = section.flatMap(SectionIndication::limit);
      if (limit.isPresent()
          && (limit.get().capBps() <= 0 || limit.get().blocks() <= in.stopMarginBlocks())) {
        return new Advice(
            new Target(TargetKind.MOVING_LIMIT, limit.get().blocks(), 0),
            0,
            Action.RUN,
            Optional.empty());
      }
      if (Double.isFinite(in.stopSignalBlocks())) {
        return new Advice(
            new Target(
                TargetKind.STOP_SIGNAL,
                Math.max(0, in.stopSignalBlocks() - in.stopMarginBlocks()),
                0),
            0,
            Action.RUN,
            Optional.empty());
      }
    }
    double permitted = finiteOr(in.permittedBps(), 0.0);
    double cap = Math.max(0.0, permitted);
    if (Double.isFinite(in.requestedBps()) && in.requestedBps() >= 0.0) {
      cap = Math.min(cap, in.requestedBps());
    }
    double speed = Math.max(0.0, in.speedBps());
    double decel = Math.max(0.0, in.serviceDecelBps2()) * config.adviceBrakeFraction();
    // S 形制动的形状取决于制动开始前的巡航速度：取所在区段的容许速度（超速时取车速）。
    double cruise = Math.max(permitted, speed);
    // 只扩大已有数据的显示范围，不扩展占用查询。高速时不能让 Boss 栏的满格距离截断反应窗口。
    double projected = Double.isFinite(reachableBps) ? Math.max(speed, reachableBps) : speed;
    double range = config.rangeBlocks() + projected * Math.max(0, leadSeconds);

    Target best = new Target(TargetKind.CLEAR, Double.NaN, permitted);
    double bestCurve = Double.POSITIVE_INFINITY;
    Optional<Target> next = Optional.empty();
    if (Double.isFinite(in.stopSignalBlocks())) {
      double distance = Math.max(0.0, in.stopSignalBlocks() - in.stopMarginBlocks());
      double curve = curveBps(distance, 0.0, cruise, decel, in.reactionSeconds(), speed);
      Target stop = new Target(TargetKind.STOP_SIGNAL, distance, 0.0);
      if (distance > 0) {
        next = Optional.of(stop);
      }
      if (distance <= range && closer(curve, distance, bestCurve, best)) {
        best = stop;
        bestCurve = curve;
      }
    } else if (preview.isPresent()) {
      var indication = preview.get();
      double distance = indication.distanceBlocks();
      if (!Double.isFinite(in.stationBlocks()) || distance < in.stationBlocks()) {
        TargetKind kind = indication.riskOnly() ? TargetKind.RISK : TargetKind.CAUTION;
        if (indication.aspect() == SignalAspect.STOP) {
          kind = TargetKind.STOP_RISK;
          distance = Math.max(0, distance - in.stopMarginBlocks());
        } else if (indication.aspect() == SignalAspect.PROCEED) {
          kind =
              indication.speedBps() < permitted - 1.0e-6
                  ? TargetKind.SPEED_LIMIT
                  : TargetKind.CLEAR;
        }
        // 当前慢速边可能先于黄灯结束。保留真实黄灯目标，建议速度仍由本段许可封顶。
        double target =
            kind == TargetKind.CAUTION
                ? indication.speedBps()
                : Math.min(permitted, indication.speedBps());
        Target signal = new Target(kind, distance, target);
        next = Optional.of(signal);
        if (kind != TargetKind.CLEAR && distance <= range) {
          best = signal;
          bestCurve =
              Math.min(
                  cruise,
                  curveBps(
                      distance, signal.endSpeedBps(), cruise, decel, in.reactionSeconds(), speed));
        }
      }
    }
    boolean stopRisk = best.kind() == TargetKind.STOP_RISK;
    if (!stopRisk
        && possibleStopBlocks.isPresent()
        && !Double.isFinite(in.stopSignalBlocks())
        && !in.stopped()
        && section.isEmpty()) {
      double raw = possibleStopBlocks.getAsDouble();
      double distance = Math.max(0.0, raw - in.stopMarginBlocks());
      if (distance <= range && (!Double.isFinite(in.stationBlocks()) || raw < in.stationBlocks())) {
        stopRisk = true;
        double curve = curveBps(distance, 0.0, cruise, decel, in.reactionSeconds(), speed);
        if (closer(curve, distance, bestCurve, best)) {
          best = new Target(TargetKind.STOP_RISK, distance, 0);
          bestCurve = curve;
        }
      }
    }
    if (Double.isFinite(in.stationBlocks())) {
      double distance = Math.max(0.0, in.stationBlocks());
      double curve = curveBps(distance, 0.0, cruise, decel, in.reactionSeconds(), speed);
      if (distance <= range && closer(curve, distance, bestCurve, best)) {
        best = new Target(TargetKind.STATION, distance, 0.0);
        bestCurve = curve;
      }
    }
    double travelled = Math.max(0.0, finiteOr(in.travelledBlocks(), 0.0));
    for (SignalLookahead.EdgeSpeedConstraint edge : in.edges()) {
      double distance = edge.distanceBlocks() - travelled;
      // 已驶入的限速边已经体现在容许速度里；只看前方比此刻容许速度低的。
      if (!(distance > 0.0) || distance > range || edge.speedLimitBps() >= permitted - 1.0e-6) {
        continue;
      }
      // 不把进站后才会遇到的慢边、或越过停车许可才会遇到的目标提前显示给司机。
      if ((Double.isFinite(in.stationBlocks()) && distance >= in.stationBlocks())
          || (Double.isFinite(in.stopSignalBlocks()) && distance >= in.stopSignalBlocks())) {
        continue;
      }
      double curve =
          curveBps(distance, edge.speedLimitBps(), cruise, decel, in.reactionSeconds(), speed);
      boolean nearest =
          next.isEmpty()
              || next.get().kind() == TargetKind.CLEAR
              || distance < next.get().distanceBlocks()
              || (Math.abs(distance - next.get().distanceBlocks()) < 1.0e-6
                  && edge.speedLimitBps() < next.get().endSpeedBps());
      boolean bindingEdge =
          closer(curve, distance, bestCurve, best)
              || (Math.abs(distance - best.distanceBlocks()) < 1.0e-6
                  && edge.speedLimitBps() < best.endSpeedBps());
      if (nearest || bindingEdge) {
        Target limit = new Target(TargetKind.SPEED_LIMIT, distance, edge.speedLimitBps());
        if (nearest) {
          next = Optional.of(limit);
        }
        if (bindingEdge) {
          best = limit;
          bestCurve = curve;
        }
      }
    }
    var following = section.flatMap(SectionIndication::limit);
    if (following.isPresent()) {
      var limit = following.get();
      double distance =
          limit.capBps() <= 0 ? 0 : Math.max(0, limit.blocks() - in.stopMarginBlocks());
      double curve =
          Math.min(
              limit.capBps(), curveBps(distance, 0, cruise, decel, in.reactionSeconds(), speed));
      if (best.kind() == TargetKind.CLEAR || closer(curve, distance, bestCurve, best)) {
        best = new Target(TargetKind.MOVING_LIMIT, limit.capBps() <= 0 ? 0 : limit.blocks(), 0);
        bestCurve = curve;
      }
      next = Optional.empty();
    }
    double suggested = Math.max(0.0, Math.min(cap, bestCurve));
    boolean binding =
        bestCurve < cap || (best.kind() == TargetKind.MOVING_LIMIT && bestCurve <= cap);
    double threshold = in.wasAdvising() ? suggested : suggested + config.brakeAdviceToleranceBps();
    boolean brake = !in.stopped() && binding && speed > MOVING_BPS && speed > threshold;
    // 只对最终目标检查一次。先确定真实制动点，再判断继续牵引是否会在反应窗口内触及它。
    double approachSpeed =
        best.kind() == TargetKind.CAUTION ? projected : Math.min(cruise, projected);
    boolean prepare =
        !brake
            && !in.stopped()
            && speed > MOVING_BPS
            && leadSeconds > 0
            && best.kind() != TargetKind.CLEAR
            && approachSpeed > best.endSpeedBps()
            && approachSpeed
                > curveBps(
                    best.kind() == TargetKind.MOVING_LIMIT
                        ? Math.max(0, best.distanceBlocks() - in.stopMarginBlocks())
                        : best.distanceBlocks(),
                    best.endSpeedBps(),
                    Math.max(cruise, approachSpeed),
                    decel,
                    in.reactionSeconds() + leadSeconds,
                    approachSpeed);
    Action action = brake ? Action.BRAKE : prepare ? Action.PREPARE : Action.RUN;
    // 变灯点可随前车前移。保留目标速度以下的正常牵引空间，避免把瞬间增大的许可显示成提速建议。
    // 移动界限的终速为零，只建议惰行，不能把零当成当前建议速度。
    if (prepare
        && (best.kind() == TargetKind.MOVING_LIMIT
            || best.kind() == TargetKind.STOP_RISK
            || ((best.kind() == TargetKind.CAUTION || best.kind() == TargetKind.SPEED_LIMIT)
                && cap > best.endSpeedBps()))) {
      boolean coast =
          speed > best.endSpeedBps() + config.brakeAdviceToleranceBps()
              || best.kind() == TargetKind.MOVING_LIMIT
              || best.kind() == TargetKind.STOP_RISK;
      action = coast ? Action.COAST : Action.HOLD;
      suggested = Math.min(suggested, coast ? speed : best.endSpeedBps());
    }
    boolean additionalStopRisk =
        stopRisk
            && (best.kind() == TargetKind.CAUTION
                || best.kind() == TargetKind.SPEED_LIMIT
                || best.kind() == TargetKind.RISK);
    return new Advice(best, suggested, action, next, additionalStopRisk);
  }

  /** 两个目标反推速度相同（多半都不收紧、都等于巡航速度）时，显示近的那个。 */
  private static boolean closer(double curve, double distance, double bestCurve, Target best) {
    if (curve < bestCurve) {
      return true;
    }
    return curve == bestCurve
        && Double.isFinite(best.distanceBlocks())
        && distance < best.distanceBlocks();
  }

  /**
   * 距离 {@code distance} 处须降到 {@code endBps} 时，此刻最高能跑多快：编表同一条 S 形常用制动曲线，先扣掉制动力爬升期间 （{@code
   * reactionSeconds}）按当前车速走过的距离。不超过巡航速度；减速度不为正时没有约束。
   *
   * @param cruiseBps 制动开始前的巡航速度
   * @param decel 常用全制动的减速度
   * @param speedBps 当前车速
   */
  static double curveBps(
      double distance,
      double endBps,
      double cruiseBps,
      double decel,
      double reactionSeconds,
      double speedBps) {
    return curveBps(
        distance, endBps, cruiseBps, decel, reactionSeconds, speedBps, Double.POSITIVE_INFINITY);
  }

  /** 按独立限速截断反推工作量，不改变制动力建立时间和曲线的巡航速度。 */
  static double curveBps(
      double distance,
      double endBps,
      double cruiseBps,
      double decel,
      double reactionSeconds,
      double speedBps,
      double ceilingBps) {
    if (!(decel > 0.0) || !Double.isFinite(decel)) {
      return Double.POSITIVE_INFINITY;
    }
    double end = Math.max(0.0, endBps);
    double reach = Math.max(0.0, speedBps) * Math.max(0.0, reactionSeconds);
    double d = Math.max(0.0, distance - reach);
    // 只用到减速度：加速度一栏随便填个正数。
    return SpeedCeiling.brakingLimitBps(
        new SpeedCurve(decel, decel), cruiseBps, end, d, ceilingBps);
  }

  private static double finiteOr(double value, double fallback) {
    return Double.isFinite(value) ? value : fallback;
  }
}
