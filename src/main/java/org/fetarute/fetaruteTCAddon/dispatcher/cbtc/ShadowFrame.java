package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.MovementAuthorityService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;

/** 主线程封存的一轮现场。后台只演算跟驰和选区出口的限制，不能代表已取得的硬授权。 不携带 Bukkit、列车、进度表、占用管理器或可执行回调。 */
record ShadowFrame(
    long sequence,
    long sampledAt,
    double length,
    double stopMargin,
    double cautionMargin,
    List<Train> trains) {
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
      OptionalDouble speedCap) {}

  record Result(long sequence, long sampledAt, List<Prediction> predictions, long computeNanos) {
    Result {
      predictions = List.copyOf(predictions);
    }

    boolean fresh(long now) {
      return now - sampledAt >= 0 && now - sampledAt <= MAX_AGE_NANOS;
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
      predictions.add(predict(train, leader, boundary, SignalAspect.PROCEED));
      leader = Optional.of(train.name());
      boundary = train.tail();
    }
    return new Result(sequence, sampledAt, predictions, System.nanoTime() - begin);
  }

  /** 从前往后处理，以便只需要直接前车的保护下界。 */
  List<Train> ordered() {
    List<Train> order = new ArrayList<>(trains);
    order.sort(Comparator.comparingDouble(Train::head).reversed().thenComparing(Train::name));
    return order;
  }

  /** 跟驰旁路和离线授权复用延时、制动和取整规则。回放可叠加更近的硬边界和更严格的原始信号。 */
  Prediction predict(
      Train train, Optional<String> leader, double boundary, SignalAspect requested) {
    double delay = MAX_AGE_NANOS / 1e9;
    double limit = boundary - delay * (train.speed() + 0.5 * delay * train.accel());
    long remaining = (long) Math.floor(Math.max(0, limit - train.head()));
    var decision =
        AUTHORITY.evaluate(
            new MovementAuthorityService.MovementAuthorityInput(
                requested,
                train.speed() + delay * train.accel(),
                train.decel(),
                OptionalLong.of(remaining),
                stopMargin,
                cautionMargin));
    return new Prediction(
        train,
        leader,
        Math.max(train.head(), limit),
        remaining,
        remaining == 0 ? SignalAspect.STOP : decision.effectiveAspect(),
        decision.recommendedMaxSpeedBps());
  }
}
