package org.fetarute.fetaruteTCAddon.integration.tcc;

import com.bergerkiller.bukkit.coasters.events.CoasterAfterChangeNodeEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterDeleteNodeEvent;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.common.bases.IntVector3;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeStorageSynchronizer;

/**
 * TCC 拆节点牌子时清理注册：TCC 摘牌、删节点都不触发 TrainCarts 的 destroy，注册表与 {@code rail_nodes} 不清就一直留着。
 *
 * <p>事件里拿不到摘下的是哪块，所以下一 tick 按现状核对：节点所在轨道方块的注册记录，轨道上已没有这个节点的牌子就清掉。 节点搬到别的轨道方块不在这里处理，重建调度图时按实地牌子重写。
 *
 * <p>本类直接引用 TCC 的事件类，只能在 TCCoasters 已启用时实例化并注册。
 */
public final class TccNodeSignListener implements Listener {

  private final SignNodeRegistry registry;
  private final SignNodeStorageSynchronizer storageSync;
  private final BiPredicate<Block, NodeId> signOnRail;
  private final Consumer<Runnable> nextTick;
  private final Consumer<String> debugLogger;

  /**
   * @param signOnRail 轨道方块上还挂着这个节点的牌子
   * @param nextTick 下一 tick 在主线程执行
   */
  public TccNodeSignListener(
      SignNodeRegistry registry,
      SignNodeStorageSynchronizer storageSync,
      BiPredicate<Block, NodeId> signOnRail,
      Consumer<Runnable> nextTick,
      Consumer<String> debugLogger) {
    this.registry = Objects.requireNonNull(registry, "registry");
    this.storageSync = Objects.requireNonNull(storageSync, "storageSync");
    this.signOnRail = Objects.requireNonNull(signOnRail, "signOnRail");
    this.nextTick = Objects.requireNonNull(nextTick, "nextTick");
    this.debugLogger = Objects.requireNonNull(debugLogger, "debugLogger");
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onNodeChanged(CoasterAfterChangeNodeEvent event) {
    schedule(event.getNode());
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onNodeDeleted(CoasterDeleteNodeEvent event) {
    schedule(event.getNode());
  }

  private void schedule(TrackNode node) {
    World world = node.getBukkitWorld();
    IntVector3 rail = node.getRailBlock(true);
    if (world == null || rail == null || !world.isChunkLoaded(rail.x >> 4, rail.z >> 4)) {
      return;
    }
    Block block = world.getBlockAt(rail.x, rail.y, rail.z);
    if (registry.get(block).isPresent()) {
      nextTick.accept(() -> reconcile(block));
    }
  }

  private void reconcile(Block block) {
    Optional<SignNodeDefinition> registered = registry.get(block);
    if (registered.isEmpty()
        || !block.getWorld().isChunkLoaded(block.getX() >> 4, block.getZ() >> 4)
        || signOnRail.test(block, registered.get().nodeId())) {
      return;
    }
    registry.remove(block);
    storageSync.delete(block, registered.get());
    debugLogger.accept(
        "TCC 节点牌子已摘下，清理注册: node="
            + registered.get().nodeId().value()
            + " @ "
            + block.getLocation());
  }
}
