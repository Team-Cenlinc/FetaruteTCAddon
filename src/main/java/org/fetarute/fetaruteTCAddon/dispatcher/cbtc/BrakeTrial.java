package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.util.Optional;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.MovementAuthorizationToken;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeTrainHandle;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.SpeedLimitRamp.Tightening;

/** 封闭试验每次只绑定当前已核验的一列车。点名帧绝不写入，之后每 tick 须重新取得正限速。 仅绑定首帧实体和原授权，不保存可重用的控车命令。拒绝、断帧、超时后永久结束本次试验。 */
final class BrakeTrial {
  /** 仅在会话内用对象身份核对。令牌不能续期或被同名列车的新令牌替换。 */
  record Target(RuntimeTrainHandle handle, MovementAuthorizationToken token) {}

  static final long MAX_GAP_NANOS = 150_000_000L;
  private Optional<Target> target;
  private final ShadowFrame.Train initial;
  private final long start;
  private final long armed;
  private long sequence;
  private long sampled;
  private int writes;
  private String state = "active";

  BrakeTrial(Target target, ShadowFrame.Train train, long tick, long now) {
    this.target = Optional.of(target);
    initial = train;
    start = sequence = tick;
    armed = sampled = now;
  }

  UUID headId() {
    return initial.headId();
  }

  String name() {
    return initial.name();
  }

  int writes() {
    return writes;
  }

  String state() {
    return state;
  }

  boolean active() {
    return state.equals("active");
  }

  void stop(String reason) {
    if (active()) {
      target = Optional.empty();
      state = reason;
    }
  }

  /** 写入点只在当前主线程同步调用，不安排下一次重试。 */
  @FunctionalInterface
  interface Apply {
    Tightening tighten(Target bound, double capBps);
  }

  void advance(
      TickSupervision guard,
      long tick,
      long now,
      Optional<MovementAuthorizationToken> token,
      Apply apply) {
    if (!active()) {
      return;
    }
    if (tick - start > 200 || now - armed >= 10_000_000_000L) {
      stop("timeout");
      return;
    }
    Optional<ShadowFrame.Prediction> selected = guard.candidate(name(), tick);
    var bound = target.orElseThrow();
    if (token.isEmpty() || token.get() != bound.token()) {
      stop("authority");
      return;
    }
    if (selected.isEmpty()
        || tick != sequence + 1
        || now <= sampled
        || now - sampled >= MAX_GAP_NANOS) {
      stop("continuity");
      return;
    }
    var p = selected.get();
    var train = p.train();
    if (!train.cars().equals(initial.cars())
        || !train.service().equals(initial.service())
        || !train.route().equals(initial.route())
        || train.routeIndex() != initial.routeIndex()) {
      stop("identity");
      return;
    }
    sequence = tick;
    sampled = now;
    switch (apply.tighten(bound, p.speedCap().orElseThrow())) {
      case LOWERED -> writes++;
      case UNAVAILABLE -> stop("control");
      case UNCHANGED -> {}
    }
  }
}
