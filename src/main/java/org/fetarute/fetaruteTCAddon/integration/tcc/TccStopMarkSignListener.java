package org.fetarute.fetaruteTCAddon.integration.tcc;

import com.bergerkiller.bukkit.coasters.events.CoasterAfterChangeNodeEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterBeforeChangeNodeEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterDeleteNodeEvent;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.coasters.tracks.TrackNodeSign;
import java.util.Objects;
import java.util.function.Consumer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.StopMarkSign;

/**
 * TCC 节点上的停车位置标改写、摘下或连节点一起删掉时，作废停车位置标缓存。
 *
 * <p>TCC 摘牌、删节点都不触发 TrainCarts 的 destroy，实体停车位置标拆掉时的作废走不到这里；不处理就要等缓存过期，期间车还按旧标志停。
 * 作废口径与实体牌子相同：整个缓存清空，已知车站在后台重走。
 *
 * <p>节点改之前与改之后各看一次有没有停车位置标，改之前的两个事件里节点上还是旧牌子：{@link CoasterBeforeChangeNodeEvent}、{@link
 * CoasterDeleteNodeEvent}。 有就在下一 tick 作废：TCC 改完要等它自己的每 tick 更新才同步给 TrainCarts，当 tick 重走可能读到旧牌子。
 * 等待作废期间再来的不重复排。不带停车位置标的节点改动（拖节点、改别的牌子）不作废。
 *
 * <p>本类直接引用 TCC 的事件类，只能在 TCCoasters 已启用时实例化并注册。
 */
public final class TccStopMarkSignListener implements Listener {

  private final Runnable invalidate;
  private final Consumer<Runnable> nextTick;
  private boolean scheduled;

  /**
   * @param invalidate 作废停车位置标缓存
   * @param nextTick 下一 tick 在主线程执行
   */
  public TccStopMarkSignListener(Runnable invalidate, Consumer<Runnable> nextTick) {
    this.invalidate = Objects.requireNonNull(invalidate, "invalidate");
    this.nextTick = Objects.requireNonNull(nextTick, "nextTick");
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onNodeChanging(CoasterBeforeChangeNodeEvent event) {
    check(event.getNode());
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onNodeChanged(CoasterAfterChangeNodeEvent event) {
    check(event.getNode());
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onNodeDeleted(CoasterDeleteNodeEvent event) {
    check(event.getNode());
  }

  private void check(TrackNode node) {
    if (scheduled || node == null || !carriesStopMark(node.getSigns())) {
      return;
    }
    scheduled = true;
    try {
      nextTick.accept(
          () -> {
            scheduled = false;
            invalidate.run();
          });
    } catch (RuntimeException ex) {
      // 排不上（插件正在停用）时不能一直挂着标记，否则以后的改动都不再作废
      scheduled = false;
      throw ex;
    }
  }

  /** 这些牌子里有没有停车位置标：只看第二行的类型名，写法不对的也算（多作废一次无妨）。 */
  static boolean carriesStopMark(TrackNodeSign[] signs) {
    if (signs == null) {
      return false;
    }
    for (TrackNodeSign sign : signs) {
      if (sign == null) {
        continue;
      }
      String[] lines = sign.getLines();
      if (lines != null && lines.length > 1 && StopMarkSign.isStopMark(lines[1])) {
        return true;
      }
    }
    return false;
  }
}
