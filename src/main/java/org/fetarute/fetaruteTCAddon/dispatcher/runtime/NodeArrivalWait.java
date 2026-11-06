package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import com.bergerkiller.bukkit.tc.rails.RailLookup.TrackedSign;
import com.bergerkiller.bukkit.tc.signactions.SignActionType;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsAutoBlockTrackProbe;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopAlignment;

/**
 * TCC 牌子等车头走到节点再处理。
 *
 * <p>TCC 的一段轨道从前一连接的中点延伸到后一连接的中点，TrainCarts 在车头进入这一段时就发牌子事件，离节点可能还有半条连接。调度按节点算区间，事件提前来，
 * 进度、时刻和停站都会早半条连接。这里把事件压到车头走到节点，行为与普通牌子一致；普通牌子车头就压在牌子上，从不排队。
 *
 * <p>同一列车的事件按到达顺序处理，先到的没处理完后到的不插队。车停住走不到时（被信号压住或停短）不能一直等，停够 {@value #STOPPED_TICKS} tick
 * 就地照做。车已经停着时来的事件（拆挂后重新触发本站牌子）当场处理，没有“走到”可等。
 */
final class NodeArrivalWait {

  /** 车头离节点不到这个距离（格）就算到了。 */
  static final double ARRIVED_BLOCKS = 1.0;

  /** 车停住这么久（tick）还没到节点，就地照做。 */
  static final int STOPPED_TICKS = 100;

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
     * @return 车头沿轨道到牌子所在节点还有多远；不用等（普通牌子、已过节点）时为空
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
  }

  private record Pending(SignActionEvent event, SignActionType action, Runnable handler) {}

  /** 一列车还没处理的牌子事件；有它就表示这列车的任务在跑。 */
  private static final class TrainQueue {
    private final Deque<Pending> pending = new ArrayDeque<>();
    private int stoppedTicks;
  }

  private final TrainWatch watch;
  private final EveryTick everyTick;
  private final Consumer<String> debugLogger;
  private final Map<Object, TrainQueue> queues = new HashMap<>();

  NodeArrivalWait(Consumer<String> debugLogger) {
    this(new GroupWatch(), NodeArrivalWait::runEveryTick, debugLogger);
  }

  NodeArrivalWait(TrainWatch watch, EveryTick everyTick, Consumer<String> debugLogger) {
    this.watch = Objects.requireNonNull(watch, "watch");
    this.everyTick = Objects.requireNonNull(everyTick, "everyTick");
    this.debugLogger = Objects.requireNonNull(debugLogger, "debugLogger");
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
      return true;
    }
    if (!watch.moving(event) || !farFromNode(event)) {
      return false;
    }
    TrainQueue created = new TrainQueue();
    created.pending.add(pending);
    if (!everyTick.start(() -> drain(train, created))) {
      return false;
    }
    queues.put(train, created);
    return true;
  }

  /**
   * @return 这列车的事件都处理完了，任务可以结束
   */
  private boolean drain(Object train, TrainQueue queue) {
    Pending first = queue.pending.peek();
    if (first == null || watch.gone(first.event())) {
      queues.remove(train);
      return true;
    }
    queue.stoppedTicks = watch.moving(first.event()) ? 0 : queue.stoppedTicks + 1;
    while (first != null) {
      if (farFromNode(first.event())) {
        if (queue.stoppedTicks < STOPPED_TICKS) {
          return false;
        }
        debugLogger.accept(
            "牌子事件等不到车头到节点，就地处理: 还差 "
                + watch.headToNode(first.event()).orElse(0.0)
                + " 格 action="
                + first.action());
      }
      queue.pending.poll();
      handle(first);
      first = queue.pending.peek();
    }
    queues.remove(train);
    return true;
  }

  /** 一个事件出错不能卡住这列车后面的事件。 */
  private void handle(Pending pending) {
    try {
      pending.event().setAction(pending.action());
      pending.handler().run();
    } catch (RuntimeException ex) {
      debugLogger.accept("处理牌子事件出错: action=" + pending.action() + " error=" + ex);
    }
  }

  private boolean farFromNode(SignActionEvent event) {
    OptionalDouble left = watch.headToNode(event);
    return left.isPresent() && left.getAsDouble() > ARRIVED_BLOCKS;
  }

  /** 按 TrainCarts 的列车读现状。 */
  private static final class GroupWatch implements TrainWatch {
    @Override
    public OptionalDouble headToNode(SignActionEvent event) {
      TrackedSign sign = event.getTrackedSign();
      if (sign == null
          || sign.isRealSign()
          || !event.hasGroup()
          || !event.hasRails()
          || !TrainCartsAutoBlockTrackProbe.isTcc(event.getRailPiece())) {
        return OptionalDouble.empty();
      }
      return StopAlignment.headToNodeOnRail(event.getGroup(), event.getRails());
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
