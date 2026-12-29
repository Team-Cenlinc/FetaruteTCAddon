package org.fetarute.fetaruteTCAddon.dispatcher.runtime.control;

import java.util.Objects;
import java.util.OptionalLong;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StopControlMode;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;

/**
 * 调度层交给驾驶员的一次控车决定：自动运行下会直接落到 TrainCarts 的那些量。
 *
 * @param aspect 信号
 * @param stopMode STOP 信号的落地模式
 * @param requestedBps 调度层给出的目标速度（格/秒）
 * @param permittedBps 执行层速度曲线处理后的容许速度（格/秒），即自动运行下会写入的限速
 * @param allowLaunch 是否允许静止列车起步（不是停车信号即允许）
 * @param distanceBlocks 到约束点（停车点、授权末端）的距离；没有时为空
 * @param envelope 随距离收紧的速度包络，从下发时的车头量起；没有时为 {@code null}
 * @param displayAspect 给驾驶员看的信号（见 {@link BrakingSignalDisplay}）；控车与起步许可只认 {@code aspect}
 */
public record DriverDirective(
    SignalAspect aspect,
    StopControlMode stopMode,
    double requestedBps,
    double permittedBps,
    boolean allowLaunch,
    OptionalLong distanceBlocks,
    SpeedEnvelope envelope,
    SignalAspect displayAspect) {

  public DriverDirective {
    Objects.requireNonNull(aspect, "aspect");
    stopMode = stopMode == null ? StopControlMode.BRAKING_TO_PLANNED_STOP : stopMode;
    distanceBlocks = distanceBlocks == null ? OptionalLong.empty() : distanceBlocks;
    displayAspect = displayAspect == null ? aspect : displayAspect;
  }

  /** 显示信号与控车信号相同。 */
  public DriverDirective(
      SignalAspect aspect,
      StopControlMode stopMode,
      double requestedBps,
      double permittedBps,
      boolean allowLaunch,
      OptionalLong distanceBlocks,
      SpeedEnvelope envelope) {
    this(aspect, stopMode, requestedBps, permittedBps, allowLaunch, distanceBlocks, envelope, null);
  }

  /** 同一拍先完成巡检又过牌时，推进放行只能收紧，不能抹掉停车指令、移动授权或慢速边。 两份决定使用同一车头里程，跨拍时不合并旧的距离样本。 */
  public DriverDirective afterSameTick(DriverDirective previous) {
    if (isStop() || !allowLaunch || envelope == null || !envelope.progressOnly()) {
      return this;
    }
    if (previous.isStop() || !previous.allowLaunch()) {
      return previous;
    }
    OptionalLong distance = previous.distanceBlocks();
    if (distanceBlocks.isPresent()
        && distanceBlocks.getAsLong() < distance.orElse(Long.MAX_VALUE)) {
      distance = distanceBlocks;
    }
    SpeedEnvelope combined = envelope.withAll(previous.envelope());
    if (previous.aspect() == SignalAspect.PROCEED || previous.envelope() == null) {
      combined = combined.withSignalCap(previous.permittedBps());
    }
    if (aspect == SignalAspect.PROCEED) {
      combined = combined.withSignalCap(permittedBps);
    }
    return new DriverDirective(
        MovementAuthorityService.strictest(previous.aspect(), aspect),
        previous.stopMode(),
        Math.min(requestedBps, previous.requestedBps()),
        Math.min(permittedBps, previous.permittedBps()),
        true,
        distance,
        combined,
        MovementAuthorityService.strictest(previous.displayAspect(), displayAspect));
  }

  /** 过牌只重新核对当前边。黄灯后的简化绿灯可以压低线路限速，解除黄灯仍要等完整巡检。 沿用上次取样的里程原点和有效期，避免短边连发把前方约束往后推。 */
  public DriverDirective retainCaution(DriverDirective progress, double travelled) {
    double cap = Math.min(progress.permittedBps(), progress.envelope().limitBps(0));
    SpeedEnvelope retained = envelope == null ? SpeedEnvelope.empty() : envelope;
    if (cap < retained.cautionTransitionLimitBps(permittedBps, travelled)) {
      retained = retained.withSignalCap(cap);
    }
    OptionalLong distance = distanceBlocks;
    if (progress.distanceBlocks().isPresent()
        && progress.distanceBlocks().getAsLong() < distance.orElse(Long.MAX_VALUE) - travelled) {
      distance = OptionalLong.of((long) (travelled + progress.distanceBlocks().getAsLong()));
    }
    return new DriverDirective(
        aspect,
        stopMode,
        Math.min(requestedBps, progress.requestedBps()),
        Math.min(permittedBps, cap),
        allowLaunch,
        distance,
        retained,
        displayAspect);
  }

  /** 是否为停车信号。 */
  public boolean isStop() {
    return aspect == SignalAspect.STOP;
  }
}
