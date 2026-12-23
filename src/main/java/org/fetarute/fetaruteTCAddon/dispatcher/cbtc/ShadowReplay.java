package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;

/** 主线程投递和领取，不等待后台。至多一轮在算、一轮待算。断样后旧结果即使完成也不得回填。 逐 tick 监督直接调用同一个纯函数，只有核验通过的结果才进入统计。 */
final class ShadowReplay {
  private final Executor executor;
  private final Optional<WaitComparison.Totals> comparison;
  private CompletableFuture<ShadowFrame.Result> running;
  private ShadowFrame pending;
  private long runningSequence;
  private long empty;
  private long trains;
  private long pairs;
  private long invalidThrough;
  private long submitted;
  private long accepted;
  private long discarded;
  private long differences;
  private long maxComputeNanos;
  private long maxAge;
  private Optional<ShadowFrame.Result> last = Optional.empty();

  record Difference(long sequence, ShadowFrame.Prediction prediction) {}

  private Optional<String> failure = Optional.empty();
  private Optional<Difference> firstDifference = Optional.empty();

  ShadowReplay(Executor executor) {
    this(executor, false);
  }

  ShadowReplay(Executor executor, boolean compare) {
    this(executor, compare, false);
  }

  ShadowReplay(Executor executor, boolean compare, boolean supervised) {
    this.executor = Objects.requireNonNull(executor);
    comparison = compare ? Optional.of(new WaitComparison.Totals(supervised)) : Optional.empty();
  }

  Optional<WaitComparison.Totals> comparison() {
    return comparison;
  }

  void offer(ShadowFrame frame) {
    if (!prepare(frame)) {
      return;
    }
    if (running == null) {
      start(frame);
    } else {
      if (pending != null) {
        discarded++;
      }
      pending = frame;
    }
  }

  private boolean prepare(ShadowFrame frame) {
    if (frame.sequence() <= submitted) {
      throw new IllegalArgumentException("sequence");
    }
    submitted = frame.sequence();
    last = Optional.empty();
    failure = Optional.empty();
    if (frame.trains().isEmpty()) {
      empty++;
      invalidate();
      return false;
    }
    return true;
  }

  /** 逐 tick 监督不排队、不建异步任务。整轮占用和时限检查通过后才记为有效样本。 */
  boolean supervise(
      ShadowFrame frame, TickSupervision guard, long stamp, TrainObservations.Budget budget) {
    if (!prepare(frame)) {
      guard.interrupt();
      return false;
    }
    var result = frame.evaluate();
    guard.check(stamp, result, budget, frame.stopMargin());
    accept(result, budget.clock().getAsLong());
    return true;
  }

  private void accept(ShadowFrame.Result result, long now) {
    failure = Optional.empty();
    last = Optional.of(result);
    if (comparison.isPresent()) {
      comparison.get().accept(result);
    }
    accepted++;
    trains += result.predictions().size();
    pairs += result.predictions().size() - 1;
    maxComputeNanos = Math.max(maxComputeNanos, result.computeNanos());
    maxAge = Math.max(maxAge, now - result.sampledAt());
    for (var p : result.predictions()) {
      if (p.aspect() != p.train().fixed()) {
        differences++;
        if (firstDifference.isEmpty()) {
          firstDifference = Optional.of(new Difference(result.sequence(), p));
        }
      }
    }
  }

  private void start(ShadowFrame frame) {
    runningSequence = frame.sequence();
    running = CompletableFuture.supplyAsync(frame::evaluate, executor);
  }

  void invalidate() {
    comparison.ifPresent(WaitComparison.Totals::resetContinuity);
    invalidThrough = submitted;
    failure = Optional.empty();
    last = Optional.empty();
    if (pending != null) {
      discarded++;
    }
    pending = null;
  }

  /** 只有完成的计算可以读取；失败、超时或更新后的旧样本均不保留为当前建议。 */
  void poll(long now) {
    poll(now, () -> true);
  }

  void poll(long now, BooleanSupplier current) {
    if (running == null || !running.isDone()) {
      return;
    }
    var completed = running;
    running = null;
    try {
      if (runningSequence != submitted || runningSequence <= invalidThrough) {
        discarded++;
        return;
      }
      var result = completed.join();
      if (!result.fresh(now) || !current.getAsBoolean()) {
        discarded++;
        last = Optional.empty();
      } else {
        accept(result, now);
      }
    } catch (CompletionException ex) {
      if (!(ex.getCause() instanceof IllegalArgumentException error)) {
        throw ex;
      }
      failure = Optional.ofNullable(error.getMessage());
      discarded++;
      last = Optional.empty();
    } finally {
      if (pending != null) {
        ShadowFrame next = pending;
        pending = null;
        if (now >= next.sampledAt() && now - next.sampledAt() < ShadowFrame.MAX_AGE_NANOS) {
          start(next);
        } else {
          discarded++;
        }
      }
    }
  }

  Optional<ShadowFrame.Result> latest(long now) {
    return last.filter(r -> r.fresh(now));
  }

  Optional<String> failure() {
    return failure;
  }

  Optional<Difference> firstDifference() {
    return firstDifference;
  }

  long empty() {
    return empty;
  }

  long trains() {
    return trains;
  }

  long pairs() {
    return pairs;
  }

  long accepted() {
    return accepted;
  }

  long discarded() {
    return discarded;
  }

  long differences() {
    return differences;
  }

  long maxComputeNanos() {
    return maxComputeNanos;
  }

  long maxAge() {
    return maxAge;
  }
}
