package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import com.bergerkiller.bukkit.tc.rails.RailLookup.TrackedSign;
import java.util.HashSet;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsAutoBlockTrackProbe;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopAlignment;

/**
 * 等车头走到 TCC 节点再动手。
 *
 * <p>TCC 牌子在车头进入节点段时就触发，离节点可能还有半条连接。回库销毁、路点停站这些要在节点上发生的事，当场做的话车会在区间里消失或停下，等走到了再做。
 *
 * <p>车停住走不到时（被信号压住或停短）不能一直等下去，停够 {@value #STOPPED_TICKS} tick 就地照做。普通牌子车头就压在牌子上，从不需要等。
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

    /** 列车已经不在了。 */
    boolean gone(SignActionEvent event);

    /** 列车在动。 */
    boolean moving(SignActionEvent event);
  }

  private final TrainWatch watch;
  private final EveryTick everyTick;
  private final Set<String> waiting = new HashSet<>();

  NodeArrivalWait() {
    this(new GroupWatch(), NodeArrivalWait::runEveryTick);
  }

  NodeArrivalWait(TrainWatch watch, EveryTick everyTick) {
    this.watch = Objects.requireNonNull(watch, "watch");
    this.everyTick = Objects.requireNonNull(everyTick, "everyTick");
  }

  /**
   * 车头到节点时执行动作。
   *
   * @param key 同一件事的标识：牌子事件可能来两次（编组与车头各一次），只排一次
   * @param event 牌子事件
   * @param action 要做的事
   * @return true 表示已排上，调用方这次不要做；false 表示不用等，调用方当场做
   */
  boolean runWhenArrived(String key, SignActionEvent event, Runnable action) {
    if (waiting.contains(key)) {
      return true;
    }
    if (!farFromNode(event)) {
      return false;
    }
    int[] stopped = {0};
    boolean started =
        everyTick.start(
            () -> {
              if (watch.gone(event)) {
                waiting.remove(key);
                return true;
              }
              stopped[0] = watch.moving(event) ? 0 : stopped[0] + 1;
              if (farFromNode(event) && stopped[0] < STOPPED_TICKS) {
                return false;
              }
              waiting.remove(key);
              action.run();
              return true;
            });
    if (started) {
      waiting.add(key);
    }
    return started;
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
        boolean done = true;
        try {
          done = task.getAsBoolean();
        } finally {
          if (done) {
            cancel();
          }
        }
      }
    }.runTaskTimer(plugin, 1L, 1L);
    return true;
  }
}
