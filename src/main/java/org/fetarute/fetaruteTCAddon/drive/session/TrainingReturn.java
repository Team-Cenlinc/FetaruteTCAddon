package org.fetarute.fetaruteTCAddon.drive.session;

import com.bergerkiller.bukkit.tc.events.seat.MemberBeforeSeatExitEvent;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.drive.driver.task.PickupSpot;

/** 训练车没有正式任务的接班站。出库时在车头两侧选落脚处，回收时再次核实，不能把人丢在区间上。 */
public final class TrainingReturn implements Listener {
  private final Map<Player, Location> returning = new IdentityHashMap<>();

  /** TrainCarts 在离座时记下出口，下一 tick 对仍在车旁的玩家执行位置修正。 仅在本次同步传送内让它使用同一落脚点，优先于站台出口，不干预普通下车和换座。 */
  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onTrainingExit(MemberBeforeSeatExitEvent event) {
    if (!event.isSeatChange() && event.getEntity() instanceof Player rider) {
      Location destination = returning.get(rider);
      if (destination != null) {
        event.setExitPosition(destination.clone(), true);
      }
    }
  }

  /** 只在实际出库点周围选位置，不使用申请命令的坐标，避免远程申请变成跨世界传送。 */
  public static Optional<Location> beside(Location base, Vector direction) {
    World world = base.getWorld();
    if (world == null) {
      return Optional.empty();
    }
    return PickupSpot.find(base.toVector(), direction, (x, y, z) -> safe(world, x, y, z))
        .map(position -> position.toLocation(world));
  }

  private static boolean safe(World world, int x, int y, int z) {
    if (y <= world.getMinHeight()
        || y + 1 >= world.getMaxHeight()
        || !world.isChunkLoaded(x >> 4, z >> 4)
        || !PickupSpot.standable(world).test(x, y, z)) {
      return false;
    }
    Material floor = world.getBlockAt(x, y - 1, z).getType();
    return floor != Material.MAGMA_BLOCK
        && floor != Material.CACTUS
        && floor != Material.CAMPFIRE
        && floor != Material.SOUL_CAMPFIRE
        && world.getBlockAt(x, y, z).getType().isAir()
        && world.getBlockAt(x, y + 1, z).getType().isAir();
  }

  private static boolean safe(Location location) {
    return location.isWorldLoaded()
        && safe(
            location.getWorld(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
  }

  /** 排除已卸载或已被堵住的落脚点。没有有效车场或站台时，最后检查本世界出生点及其周围。 */
  static Optional<Location> target(
      Optional<Location> depot, Optional<Location> platform, World world) {
    return depot
        .filter(TrainingReturn::safe)
        .or(() -> platform.filter(TrainingReturn::safe))
        .or(
            () -> {
              Location spawn = world.getSpawnLocation();
              return Optional.of(spawn).filter(TrainingReturn::safe).or(() -> beside(spawn, null));
            });
  }

  /** 由传送操作负责离座。没有落脚点或传送被取消时不强制下车，保留编组稍后重试。 */
  boolean move(Player rider, Optional<Location> target) {
    if (target.isEmpty() || returning.putIfAbsent(rider, target.get()) != null) {
      return false;
    }
    try {
      return rider.teleport(target.get().clone());
    } finally {
      returning.remove(rider);
    }
  }
}
