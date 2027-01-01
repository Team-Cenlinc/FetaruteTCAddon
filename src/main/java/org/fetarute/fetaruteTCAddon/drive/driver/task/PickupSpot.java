package org.fetarute.fetaruteTCAddon.drive.driver.task;

import java.util.Optional;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.util.Vector;

/** 岗位传送和清客共用的落脚检查。只在主线程读取已加载方块，具体选点可独立测试。 */
public final class PickupSpot {

  /** 离车头横向多远找落脚处（格），先近后远。 */
  private static final double[] SIDE_BLOCKS = {2.0, 1.5, 3.0};

  /** 落脚处的高度在车头所在高度上下各试一格。 */
  private static final int[] HEIGHT_OFFSETS = {0, 1, -1};

  /** 一个方块位置能不能站人：脚下实心，脚和头所在的两格可以通过。 */
  @FunctionalInterface
  public interface Standable {
    boolean test(int x, int y, int z);
  }

  private PickupSpot() {}

  /** 车站牌、铁轨与液体都可能允许碰撞穿过，不能只靠 isPassable 判断脚下与头顶。 */
  public static Standable standable(World world) {
    return (x, y, z) -> {
      if (y <= world.getMinHeight()
          || y + 1 >= world.getMaxHeight()
          || !world.isChunkLoaded(x >> 4, z >> 4)) {
        return false;
      }
      var ground = world.getBlockAt(x, y - 1, z);
      Material floor = ground.getType();
      return floor.isSolid()
          && !ground.isPassable()
          && floor != Material.MAGMA_BLOCK
          && floor != Material.CACTUS
          && floor != Material.CAMPFIRE
          && floor != Material.SOUL_CAMPFIRE
          && world.getBlockAt(x, y, z).getType().isAir()
          && world.getBlockAt(x, y + 1, z).getType().isAir();
    };
  }

  /** 延迟传送前复核落脚点，区块已卸载时不能同步加载。 */
  public static boolean safe(Location location) {
    return location.isWorldLoaded()
        && standable(location.getWorld())
            .test(location.getBlockX(), location.getBlockY(), location.getBlockZ());
  }

  /** 建图同步的车站坐标是牌子中心。保留安全的手工站点及朝向，否则在牌子上方找有支撑的两格净空。 最多跨过牌子、依附方块和站台面。找不到时由调用方按实际站台选侧面。 */
  static Optional<Location> station(Location anchor) {
    if (!anchor.isWorldLoaded()) {
      return Optional.empty();
    }
    World world = anchor.getWorld();
    Standable test = standable(world);
    int x = anchor.getBlockX(), y = anchor.getBlockY(), z = anchor.getBlockZ();
    for (int dy = 0; dy <= 3; dy++) {
      if (test.test(x, y + dy, z)) {
        // 玩家宽 0.6、高 1.8 格。偏移超出本格净空时回到方块底面中心。
        if (dy == 0
            && anchor.getY() - y <= 0.2
            && Math.abs(anchor.getX() - x - 0.5) <= 0.2
            && Math.abs(anchor.getZ() - z - 0.5) <= 0.2) {
          return Optional.of(anchor);
        }
        return Optional.of(
            new Location(world, x + 0.5, y + dy, z + 0.5, anchor.getYaw(), anchor.getPitch()));
      }
    }
    return Optional.empty();
  }

  /**
   * 车头两侧找落脚处。
   *
   * @param head 车头车厢的位置
   * @param travel 列车走向（只取水平分量）；为空或水平分量为零时按东西南北四个方向试
   * @return 落脚点（方块底面中心）；都站不住时为空
   */
  public static Optional<Vector> find(Vector head, Vector travel, Standable standable) {
    if (head == null || standable == null) {
      return Optional.empty();
    }
    Vector[] sides = sides(travel);
    for (double distance : SIDE_BLOCKS) {
      for (Vector side : sides) {
        Optional<Vector> spot = spotAt(head, side, distance, standable);
        if (spot.isPresent()) {
          return spot;
        }
      }
    }
    return Optional.empty();
  }

  /**
   * 只在指定的一侧找落脚处（例如站台在哪一侧已知时，不落到轨道那一侧）。
   *
   * @param car 车厢的位置
   * @param side 往哪一侧找（只取水平分量）
   * @return 落脚点（方块底面中心）；这一侧都站不住时为空
   */
  public static Optional<Vector> findOnSide(Vector car, Vector side, Standable standable) {
    if (car == null || side == null || standable == null) {
      return Optional.empty();
    }
    double length = Math.hypot(side.getX(), side.getZ());
    if (length < 1.0e-6) {
      return Optional.empty();
    }
    Vector unit = new Vector(side.getX() / length, 0.0, side.getZ() / length);
    for (double distance : SIDE_BLOCKS) {
      Optional<Vector> spot = spotAt(car, unit, distance, standable);
      if (spot.isPresent()) {
        return spot;
      }
    }
    return Optional.empty();
  }

  /** 从 {@code from} 沿水平单位向量 {@code unit} 走 {@code distance} 格处，高度上下各试一格。 */
  private static Optional<Vector> spotAt(
      Vector from, Vector unit, double distance, Standable standable) {
    int x = (int) Math.floor(from.getX() + unit.getX() * distance);
    int z = (int) Math.floor(from.getZ() + unit.getZ() * distance);
    int baseY = (int) Math.floor(from.getY());
    for (int dy : HEIGHT_OFFSETS) {
      int y = baseY + dy;
      if (standable.test(x, y, z)) {
        return Optional.of(new Vector(x + 0.5, y, z + 0.5));
      }
    }
    return Optional.empty();
  }

  /** 与走向垂直的两侧；走向不明时取四个方向。 */
  private static Vector[] sides(Vector travel) {
    if (travel != null) {
      double length = Math.hypot(travel.getX(), travel.getZ());
      if (length > 1.0e-6) {
        double x = travel.getX() / length;
        double z = travel.getZ() / length;
        return new Vector[] {new Vector(-z, 0.0, x), new Vector(z, 0.0, -x)};
      }
    }
    return new Vector[] {
      new Vector(1.0, 0.0, 0.0),
      new Vector(-1.0, 0.0, 0.0),
      new Vector(0.0, 0.0, 1.0),
      new Vector(0.0, 0.0, -1.0)
    };
  }
}
