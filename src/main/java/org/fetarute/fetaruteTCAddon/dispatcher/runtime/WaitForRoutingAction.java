package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import com.bergerkiller.bukkit.tc.actions.MemberAction;
import com.bergerkiller.bukkit.tc.actions.WaitAction;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * 等 TrainCarts 寻路完成再发车：寻路期间查不到路由，这时按两点连线猜的方向可能开反。
 *
 * <p>放在动作队列里等，发车命令算已接受：不用退回调度层重试，停车时也和普通发车动作一起被清掉。等待有上限，寻路迟迟不结束时照常发车。
 */
class WaitForRoutingAction extends MemberAction implements WaitAction {

  /** 最多等多久（tick）。 */
  static final int MAX_WAIT_TICKS = 600;

  private final BooleanSupplier routing;
  private final Runnable launch;
  private int waitedTicks;

  /**
   * @param routing TrainCarts 还在寻路
   * @param launch 等完之后发车
   */
  WaitForRoutingAction(BooleanSupplier routing, Runnable launch) {
    this.routing = Objects.requireNonNull(routing, "routing");
    this.launch = Objects.requireNonNull(launch, "launch");
  }

  @Override
  public boolean update() {
    if (keepWaiting()) {
      holdTrain();
      return false;
    }
    launch.run();
    return true;
  }

  void holdTrain() {
    getGroup().stop();
  }

  /** 这一 tick 还要不要等。 */
  boolean keepWaiting() {
    if (waitedTicks >= MAX_WAIT_TICKS || !routing.getAsBoolean()) {
      return false;
    }
    waitedTicks++;
    return true;
  }

  @Override
  public boolean isMovementSuppressed() {
    return true;
  }
}
