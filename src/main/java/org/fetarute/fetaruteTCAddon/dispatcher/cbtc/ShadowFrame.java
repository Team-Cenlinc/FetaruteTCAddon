package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.MovementAuthorityService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;

/** 主线程封存的一轮现场。后台演算跟驰和选区出口限制，可选叠加固定授权快照。计算结果不能控车。 不携带 Bukkit、列车、进度表、占用管理器或可执行回调。 */
record ShadowFrame(
    long sequence,
    long sampledAt,
    double length,
    double stopMargin,
    double cautionMargin,
    List<Train> trains,
    Optional<FixedReplay.Frame> fixedReplay,
    OptionalDouble stationBoundary) {
  ShadowFrame(
      long sequence,
      long sampledAt,
      double length,
      double stopMargin,
      double cautionMargin,
      List<Train> trains,
      Optional<FixedReplay.Frame> fixedReplay) {
    this(
        sequence,
        sampledAt,
        length,
        stopMargin,
        cautionMargin,
        trains,
        fixedReplay,
        OptionalDouble.empty());
  }

  ShadowFrame(
      long sequence,
      long sampledAt,
      double length,
      double stopMargin,
      double cautionMargin,
      List<Train> trains) {
    this(sequence, sampledAt, length, stopMargin, cautionMargin, trains, Optional.empty());
  }

  static final long MAX_AGE_NANOS = 400_000_000L;
  private static final MovementAuthorityService AUTHORITY = new MovementAuthorityService();

  ShadowFrame {
    trains = List.copyOf(trains);
    if (!Double.isFinite(length) || length <= 0) {
      throw new IllegalArgumentException("length");
    }
  }

  /** 接续可能沿用编组甚至交路，换票或任务标记变化时不得跨班次比较。 */
  record Service(
      Optional<String> ticket, Optional<String> duty, Optional<String> uid, Optional<String> run) {
    Optional<String> identity() {
      return uid.or(() -> run);
    }
  }

  /** 里程从选区入口沿行驶方向递增，头尾已包含模型端部和定位余量。 */
  record Train(
      String name,
      List<UUID> cars,
      Service service,
      String routeCode,
      UUID route,
      int routeIndex,
      double head,
      double tail,
      double speed,
      double accel,
      double decel,
      SignalAspect fixed) {
    UUID headId() {
      return cars.getFirst();
    }

    /** 预测和降级制动都按同一最大加速度扣除观测延迟内可能走过的距离。 */
    double travelDuring(double seconds) {
      return seconds * (speed + 0.5 * seconds * accel);
    }

    /** 只求给定制动距离内的速度上界，正常监督与制动降级共用同一常用制动比例。 */
    double brakingLimit(double room, double fraction) {
      return Math.sqrt(2 * decel * fraction * room);
    }

    Train {
      cars = List.copyOf(cars);
      if (!Double.isFinite(head)
          || !Double.isFinite(tail)
          || head <= tail
          || !Double.isFinite(speed)
          || speed < 0
          || !Double.isFinite(accel)
          || accel < 0
          || !Double.isFinite(decel)
          || decel <= 0
          || cars.isEmpty()) {
        throw new IllegalArgumentException("invalid " + name);
      }
    }
  }

  record Prediction(
      Train train,
      Optional<String> leader,
      double limit,
      long remaining,
      SignalAspect aspect,
      OptionalDouble speedCap,
      OptionalDouble fixedEnd) {}

  record Result(
      long sequence,
      long sampledAt,
      List<Prediction> predictions,
      Map<UUID, WaitComparison.Sample> waits,
      long computeNanos) {
    Result {
      predictions = List.copyOf(predictions);
      waits = Map.copyOf(waits);
    }

    boolean fresh(long now) {
      return now - sampledAt >= 0 && now - sampledAt < MAX_AGE_NANOS;
    }
  }

  /** 与直前列车比较，不预支前车位移。预扣整个有效期内的最坏加速位移，按届时速度计算制动。 */
  Result evaluate() {
    long begin = System.nanoTime();
    var order = ordered();
    List<Prediction> predictions = new ArrayList<>(order.size());
    Optional<String> leader = Optional.empty();
    double boundary = length;
    for (Train train : order) {
      if (train.head() > boundary || train.tail() < 0) {
        throw new IllegalArgumentException("overlap/boundary " + train.name());
      }
      if (fixedReplay.isPresent()) {
        double hardEnd = fixedReplay.get().end(train, length);
        predictions.add(replay(train, leader, boundary, hardEnd));
      } else {
        predictions.add(predict(train, leader, boundary, SignalAspect.PROCEED));
      }
      leader = Optional.of(train.name());
      boundary = followingBoundary(train.tail());
    }
    Map<UUID, WaitComparison.Sample> waits =
        fixedReplay.isPresent()
            ? WaitComparison.evaluate(this, order, fixedReplay.get())
            : Map.of();
    return new Result(sequence, sampledAt, predictions, waits, System.nanoTime() - begin);
  }

  /** 前车尚未完成固定交接时，后车的制动终点不能进入出口站台保护范围。 */
  double followingBoundary(double tail) {
    return Math.min(tail, stationBoundary.orElse(Double.POSITIVE_INFINITY));
  }

  /** 固定信号、前车及硬授权共同收紧终点。STOP 只显示车头，不能展示为可用余量。 */
  Prediction replay(Train train, Optional<String> leader, double ahead, double hardEnd) {
    return predict(
        train,
        leader,
        Math.min(ahead, hardEnd),
        train.fixed(),
        stopMargin,
        OptionalDouble.of(hardEnd));
  }

  /** 从前往后处理，以便只需要直接前车的保护下界。 */
  List<Train> ordered() {
    // 连续帧已按后车到前车核对过次序，反向视图无需再复制、排序。离线输入仍允许乱序。
    for (int i = 1; i < trains.size(); i++) {
      if (trains.get(i - 1).head() >= trains.get(i).head()) {
        List<Train> order = new ArrayList<>(trains);
        order.sort(Comparator.comparingDouble(Train::head).reversed().thenComparing(Train::name));
        return order;
      }
    }
    return trains.reversed();
  }

  /** 跟驰旁路和离线授权复用延时、制动和取整规则。回放可叠加更近的硬边界和更严格的原始信号。 */
  Prediction predict(
      Train train, Optional<String> leader, double boundary, SignalAspect requested) {
    return predict(train, leader, boundary, requested, stopMargin, OptionalDouble.empty());
  }

  /** 跟驰对照还须遵守当前跟车停车余量。固定回放继续按原授权参数计算。 */
  Prediction predict(
      Train train,
      Optional<String> leader,
      double boundary,
      SignalAspect requested,
      double minimumMargin) {
    return predict(train, leader, boundary, requested, minimumMargin, OptionalDouble.empty());
  }

  private Prediction predict(
      Train train,
      Optional<String> leader,
      double boundary,
      SignalAspect requested,
      double minimumMargin,
      OptionalDouble fixedEnd) {
    double delay = MAX_AGE_NANOS / 1e9;
    double limit = boundary - train.travelDuring(delay);
    long remaining = (long) Math.floor(Math.max(0, limit - train.head()));
    var decision =
        AUTHORITY.evaluate(
            new MovementAuthorityService.MovementAuthorityInput(
                requested,
                train.speed() + delay * train.accel(),
                train.decel(),
                OptionalLong.of(remaining),
                minimumMargin,
                cautionMargin));
    var aspect = remaining == 0 ? SignalAspect.STOP : decision.effectiveAspect();
    // 一次构造最终结果。固定回放的停车许可收至车头，跟驰对照仍保留实测余量。
    boolean stopped = fixedEnd.isPresent() && aspect == SignalAspect.STOP;
    return new Prediction(
        train,
        leader,
        stopped ? train.head() : Math.max(train.head(), limit),
        stopped ? 0 : remaining,
        aspect,
        stopped ? OptionalDouble.of(0) : decision.recommendedMaxSpeedBps(),
        fixedEnd);
  }
}
