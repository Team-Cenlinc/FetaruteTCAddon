package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import com.bergerkiller.bukkit.tc.signactions.SignActionType;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsAutoBlockTrackProbe;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopAlignment;

/**
 * TCC 轨道上的牌子等车头走到节点再处理。
 *
 * <p>TCC 的一段轨道从前一连接的中点延伸到后一连接的中点，TrainCarts 在车头进入这一段时就发牌子事件，离节点可能还有半条连接。调度按节点算区间，事件提前来，
 * 进度、时刻和停站都会早半条连接。这里把事件压到车头走到节点，行为与普通轨道一致；普通轨道上车头就压在牌子上，从不排队。
 *
 * <p>同一列车的事件按到达顺序处理，先到的没处理完后到的不插队。车已经停着时来的事件（拆挂后重新触发本站牌子）当场处理，没有“走到”可等。
 *
 * <p>车走不到节点时不能一直等：限速放开却停着的，停够 {@value #STOPPED_TICKS} tick 就地处理；被限速压住的（信号、全网重建）是在等放行，等到 {@value
 * #HELD_TICKS} tick 才就地处理。
 */
final class NodeArrivalWait {

  /** 车头离节点不到这个距离（格）就算到了。 */
  static final double ARRIVED_BLOCKS = 1.0;

  /** 限速放开却停着这么久（tick）还没到节点，就地处理。 */
  static final int STOPPED_TICKS = 100;

  /** 被限速压住这么久（tick）还没到节点，就地处理。 */
  static final int HELD_TICKS = 6000;

  /** 限速低于这个值（格/tick）算被压住。 */
  static final double HELD_SPEED_LIMIT = 0.001;

  /** 量一次距离后最多隔这么多 tick 再量；限速一放高就马上再量。 */
  static final int MAX_SKIP_TICKS = 20;

  /** 每 tick 跑一次任务，任务返回 true 就结束。 */
  interface EveryTick {
    /**
     * @return 排不上（插件不可用）时为 false
     */
    boolean start(BooleanSupplier task);
  }

  /** 从牌子事件读列车现状。 */
  interface TrainWatch {
    /**
     * @return 车头沿轨道到牌子所在节点还有多远；不用等（普通轨道、已过节点、量不出）时为空
     */
    OptionalDouble headToNode(SignActionEvent event);

    /**
     * @return 事件所属的列车；没有列车时为 {@code null}
     */
    Object train(SignActionEvent event);

    /** 列车已经不在了。 */
    boolean gone(SignActionEvent event);

    /** 列车在动。 */
    boolean moving(SignActionEvent event);

    /**
     * @return 列车此刻的限速（格/tick）
     */
    double speedLimit(SignActionEvent event);

    /**
     * @return 写日志用的列车与牌子
     */
    String label(SignActionEvent event);
  }

  private record Pending(SignActionEvent event, SignActionType action, Runnable handler) {}

  /** 一列车还没处理的牌子事件；有它就表示这列车的任务在跑。 */
  private static final class TrainQueue {
    private final Deque<Pending> pending = new ArrayDeque<>();
    private int stoppedTicks;
    private int heldTicks;
    private int skipTicks;
    private double limitWhenMeasured;
  }

  private final TrainWatch watch;
  private final EveryTick everyTick;
  private final Consumer<String> debugLogger;
  private final BiConsumer<String, RuntimeException> errorLogger;
  private final Map<Object, TrainQueue> queues = new HashMap<>();

  NodeArrivalWait(Consumer<String> debugLogger) {
    this(new GroupWatch(), NodeArrivalWait::runEveryTick, debugLogger, NodeArrivalWait::logError);
  }

  NodeArrivalWait(
      TrainWatch watch,
      EveryTick everyTick,
      Consumer<String> debugLogger,
      BiConsumer<String, RuntimeException> errorLogger) {
    this.watch = Objects.requireNonNull(watch, "watch");
    this.everyTick = Objects.requireNonNull(everyTick, "everyTick");
    this.debugLogger = Objects.requireNonNull(debugLogger, "debugLogger");
    this.errorLogger = Objects.requireNonNull(errorLogger, "errorLogger");
  }

  /**
   * 要等车头到节点时把事件排起来。
   *
   * @param event 牌子事件；事件对象会留到处理时再用
   * @param handler 处理这个事件
   * @return true 表示已排上，调用方这次不要处理；false 表示不用等，调用方当场处理
   */
  boolean deferUntilArrived(SignActionEvent event, Runnable handler) {
    Object train = watch.train(event);
    if (train == null) {
      return false;
    }
    Pending pending = new Pending(event, event.getAction(), handler);
    TrainQueue queue = queues.get(train);
    if (queue != null) {
      queue.pending.add(pending);
      debugLogger.accept("牌子事件排在前面的事件之后: " + watch.label(event));
      return true;
    }
    if (!watch.moving(event)) {
      return false;
    }
    OptionalDouble left = watch.headToNode(event);
    if (!isFar(left)) {
      return false;
    }
    TrainQueue created = new TrainQueue();
    created.pending.add(pending);
    if (!everyTick.start(() -> drain(train, created))) {
      return false;
    }
    queues.put(train, created);
    debugLogger.accept("牌子事件等车头到节点: " + watch.label(event) + " 还差 " + left.getAsDouble() + " 格");
    return true;
  }

  /**
   * 把这个事件所属列车排着的事件按顺序处理完。车头已经到了后面的点时，前面排着的节点不能落在后面。
   *
   * @param event 后面那个点的牌子事件
   */
  void flush(SignActionEvent event) {
    flushTrain(watch.train(event));
  }

  /**
   * 把这列车排着的事件按顺序处理完（列车要卸载时用：TrainCarts 认为这些牌子已经激活过，重新加载后不再发事件）。
   *
   * @param train 列车；没有排队时什么也不做
   */
  void flushTrain(Object train) {
    TrainQueue queue = train == null ? null : queues.get(train);
    if (queue == null) {
      return;
    }
    Pending pending = queue.pending.poll();
    while (pending != null) {
      debugLogger.accept("牌子事件提前处理: " + watch.label(pending.event()));
      handle(pending);
      pending = queue.pending.poll();
    }
  }

  /**
   * @return 这列车的事件都处理完了，任务可以结束
   */
  private boolean drain(Object train, TrainQueue queue) {
    Pending first = queue.pending.peek();
    if (first == null) {
      queues.remove(train);
      return true;
    }
    if (watch.gone(first.event())) {
      debugLogger.accept(
          "列车已不在，丢弃 " + queue.pending.size() + " 个排队的牌子事件: " + watch.label(first.event()));
      queues.remove(train);
      return true;
    }
    double limit = watch.speedLimit(first.event());
    countStop(queue, watch.moving(first.event()), limit);
    boolean waitedLongEnough = queue.stoppedTicks >= STOPPED_TICKS || queue.heldTicks >= HELD_TICKS;
    if (limit > queue.limitWhenMeasured) {
      queue.skipTicks = 0;
    }
    if (queue.skipTicks > 0 && !waitedLongEnough) {
      queue.skipTicks--;
      return false;
    }
    while (first != null) {
      OptionalDouble left = watch.headToNode(first.event());
      if (isFar(left)) {
        if (!waitedLongEnough) {
          queue.limitWhenMeasured = limit;
          queue.skipTicks = ticksBeforeArrival(left.getAsDouble(), limit);
          return false;
        }
        debugLogger.accept(
            "牌子事件等不到车头到节点，就地处理: "
                + watch.label(first.event())
                + " 还差 "
                + left.getAsDouble()
                + " 格");
      } else {
        debugLogger.accept("车头到节点，处理牌子事件: " + watch.label(first.event()));
      }
      queue.pending.poll();
      handle(first);
      first = queue.pending.peek();
    }
    queues.remove(train);
    return true;
  }

  private static void countStop(TrainQueue queue, boolean moving, double limit) {
    if (moving) {
      queue.stoppedTicks = 0;
      queue.heldTicks = 0;
    } else if (limit < HELD_SPEED_LIMIT) {
      queue.heldTicks++;
    } else {
      queue.stoppedTicks++;
    }
  }

  /**
   * 按限速（TrainCarts 的硬上限）算，车头至少还要这么多 tick 才走得到节点，这期间不用量。
   *
   * @param left 车头到节点还有多远（格）
   * @param limit 限速（格/tick）
   */
  private static int ticksBeforeArrival(double left, double limit) {
    if (limit < HELD_SPEED_LIMIT) {
      return MAX_SKIP_TICKS;
    }
    double ticks = (left - ARRIVED_BLOCKS) / limit;
    return (int) Math.min(MAX_SKIP_TICKS, Math.max(0.0, Math.floor(ticks) - 1.0));
  }

  /** 一个事件出错不能卡住这列车后面的事件。 */
  private void handle(Pending pending) {
    try {
      pending.event().setAction(pending.action());
      pending.handler().run();
    } catch (RuntimeException ex) {
      errorLogger.accept(
          "处理牌子事件出错: " + watch.label(pending.event()) + " action=" + pending.action(), ex);
    }
  }

  private static boolean isFar(OptionalDouble left) {
    return left.isPresent() && left.getAsDouble() > ARRIVED_BLOCKS;
  }

  private static void logError(String message, RuntimeException ex) {
    Logger.getLogger(NodeArrivalWait.class.getName()).log(Level.WARNING, message, ex);
  }

  /** 按 TrainCarts 的列车读现状。 */
  static final class GroupWatch implements TrainWatch {
    @Override
    public OptionalDouble headToNode(SignActionEvent event) {
      try {
        if (!event.hasGroup()
            || !event.hasRails()
            || !TrainCartsAutoBlockTrackProbe.isTcc(event.getRailPiece())) {
          return OptionalDouble.empty();
        }
        return StopAlignment.headToNodeOnRail(event.getGroup(), event.getRails());
      } catch (RuntimeException | LinkageError ex) {
        // 量不出就按到了算：这段每 tick 都跑，抛出去这列车的事件就再也处理不了
        return OptionalDouble.empty();
      }
    }

    @Override
    public Object train(SignActionEvent event) {
      return event.hasGroup() ? event.getGroup() : null;
    }

    @Override
    public boolean gone(SignActionEvent event) {
      MinecartGroup group = event.getGroup();
      return group == null || !group.isValid();
    }

    @Override
    public boolean moving(SignActionEvent event) {
      return event.getGroup().isMoving();
    }

    @Override
    public double speedLimit(SignActionEvent event) {
      return event.getGroup().getProperties().getSpeedLimit();
    }

    @Override
    public String label(SignActionEvent event) {
      MinecartGroup group = event.getGroup();
      return "train="
          + (group == null ? "-" : group.getProperties().getTrainName())
          + " sign="
          + event.getLine(2);
    }
  }

  private static boolean runEveryTick(BooleanSupplier task) {
    JavaPlugin plugin;
    try {
      plugin = JavaPlugin.getProvidingPlugin(NodeArrivalWait.class);
    } catch (RuntimeException ex) {
      return false;
    }
    if (!plugin.isEnabled()) {
      return false;
    }
    new BukkitRunnable() {
      @Override
      public void run() {
        if (task.getAsBoolean()) {
          cancel();
        }
      }
    }.runTaskTimer(plugin, 1L, 1L);
    return true;
  }
}
