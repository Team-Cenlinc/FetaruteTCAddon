package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import com.bergerkiller.bukkit.common.bases.IntVector3;
import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import com.bergerkiller.bukkit.tc.properties.CartPropertiesStore;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Minecart;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailPathFootprintRasterizer;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.PhysicalRailFootprintPolicy;

/** 一次预览的主线程里程表。每个轨道原点只能出现一次，按轨道方块常数时间定位， 再在当前真实路径上投影。绝不按欧氏最近邻换股道，后台只接收投影后的数值。 */
final class SectionIndex {
  record Piece(
      RailBlockPos rail,
      IntVector3 origin,
      RailPath path,
      boolean forward,
      double start,
      Set<EdgeId> edges) {
    double distance(double local) {
      return start + (forward ? local : path.getTotalDistance() - local);
    }

    /** 方向取投影所在的局部切线，长曲线两端连线不参与判断。 */
    Optional<Position> locate(RailPath actual, Vector world, Vector motion) {
      if (!path.equals(actual)) {
        return Optional.empty();
      }
      Vector point =
          new Vector(world.getX() - rail.x(), world.getY() - rail.y(), world.getZ() - rail.z());
      return RailPathFootprintRasterizer.locate(path, point)
          .map(
              location -> {
                double dot = path.getSegments()[location.segmentIndex()].mot.dot(motion);
                return new Position(distance(location.distanceFromStart()), forward ? dot : -dot);
              });
    }
  }

  record Position(double metres, double direction) {}

  private final Map<IntVector3, Piece> byRail = new HashMap<>();
  private final List<Piece> order = new ArrayList<>();

  private static final int END_RADIUS = 16;
  private final List<BoundingBox> endQueries = new ArrayList<>(2);
  private int endCount;
  private long endCalls;
  private long endCarts;
  private long endRejected;
  private long peakEndNanos;

  /** 只在 info 时汇总。车辆数按每次空间查询返回的候选累计，峰值按整轮端部核验计。 */
  record EndStats(long calls, long carts, long rejected, long peakNanos) {}

  EndStats endStats() {
    return new EndStats(endCalls, endCarts, endRejected, peakEndNanos);
  }

  /** 车辆生成和传送也可能在选区外改变端部出清判断。复用同一对查询框。 */
  boolean nearEnd(Location location) {
    for (var box : endQueries) {
      if (box.contains(location.getX(), location.getY(), location.getZ())) {
        return true;
      }
    }
    return false;
  }

  /** 只在两个端部框沿同一坐标轴相交时合并。并集不增加加载检查范围，也不会带入斜向空角的邻线车辆。 */
  void endpoint(Vector anchor) {
    var box = BoundingBox.of(anchor, END_RADIUS, END_RADIUS, END_RADIUS);
    if (++endCount == 2) {
      var first = endQueries.getFirst();
      var aligned =
          (Double.compare(first.getMinX(), box.getMinX()) == 0 ? 1 : 0)
              + (Double.compare(first.getMinY(), box.getMinY()) == 0 ? 1 : 0)
              + (Double.compare(first.getMinZ(), box.getMinZ()) == 0 ? 1 : 0);
      if (aligned >= 2 && first.overlaps(box)) {
        first.union(box);
        return;
      }
    }
    endQueries.add(box);
  }

  /** 冷启动时可能只看到区间外的轮轴。仅有待发布的列车时查询两端已加载的实体空间索引， 对未被轨道成员表覆盖的矿车只做保守排除，不按直线距离分配股道或前车。 */
  void checkEnds(World world, Set<UUID> members, TrainObservations.Budget budget) {
    long start = System.nanoTime();
    boolean complete = false;
    try {
      verifyEnds(world, members, budget);
      budget.check();
      complete = true;
    } finally {
      if (!complete) {
        endRejected++;
      }
      peakEndNanos = Math.max(peakEndNanos, System.nanoTime() - start);
    }
  }

  private void verifyEnds(World world, Set<UUID> members, TrainObservations.Budget budget) {
    if (endCount != 2) {
      throw new IllegalStateException("handover endpoints");
    }
    for (var end : endQueries) {
      budget.check();
      for (int x = ((int) Math.floor(end.getMinX())) >> 4;
          x <= ((int) Math.floor(end.getMaxX())) >> 4;
          x++) {
        for (int z = ((int) Math.floor(end.getMinZ())) >> 4;
            z <= ((int) Math.floor(end.getMaxZ())) >> 4;
            z++) {
          if (!world.isChunkLoaded(x, z)) {
            throw new IllegalArgumentException("handover unloaded");
          }
        }
      }
      budget.check();
      endCalls++;
      var nearby = world.getNearbyEntities(end, e -> e instanceof Minecart);
      endCarts += nearby.size();
      for (var entity : nearby) {
        budget.check();
        if (members.contains(entity.getUniqueId())) {
          continue;
        }
        var cart = CartPropertiesStore.getByUUID(entity.getUniqueId());
        if (cart == null || entity.getWorld() != world) {
          throw new IllegalArgumentException("handover unknown");
        }
        var model = cart.getModel();
        if (model == null) {
          throw new IllegalArgumentException("handover length");
        }
        double padding = padding(model.getCartLength());
        if (!clearOfBody(entity.getLocation(), padding, budget)) {
          throw new IllegalArgumentException("handover endpoint");
        }
      }
    }
  }

  /** 端部搜索半径外另留一格取整误差，超长模型不参与此阶段推演。 */
  static double padding(double length) {
    var padding = PhysicalRailFootprintPolicy.requiredCenterWalkDistanceBlocks(length);
    if (padding.isEmpty() || padding.getAsDouble() > END_RADIUS - 1) {
      throw new IllegalArgumentException("handover length");
    }
    return padding.getAsDouble();
  }

  private record Chunk(int x, int z) {}

  private final Map<Chunk, Set<RailFootprintCell>> footprint = new HashMap<>();
  private double length;

  /** 复用勘测已核验的格子。TCC 的轨道原点可能远离实际车体，不能只索引原点。 */
  void cover(RailFootprintCell cell) {
    footprint
        .computeIfAbsent(new Chunk(cell.x() >> 4, cell.z() >> 4), k -> new HashSet<>())
        .add(cell);
  }

  /** 空间距离只用于证明车体不可能触到选区，不能判定股道、前车或剩余里程。 中心至任一覆盖格的直线距离是轨道弧长的下界，接触边界时仍不出清。 */
  boolean clearOfBody(Location center, double padding, TrainObservations.Budget budget) {
    if (footprint.isEmpty()
        || !Double.isFinite(padding)
        || padding <= 0
        || padding > END_RADIUS - 1
        || !Double.isFinite(center.getX())
        || !Double.isFinite(center.getY())
        || !Double.isFinite(center.getZ())) {
      return false;
    }
    int radius = (int) Math.ceil(padding) + 1;
    int count = 0;
    for (int x = (center.getBlockX() - radius) >> 4;
        x <= ((center.getBlockX() + radius) >> 4);
        x++) {
      for (int z = (center.getBlockZ() - radius) >> 4;
          z <= ((center.getBlockZ() + radius) >> 4);
          z++) {
        budget.check();
        var cells = footprint.get(new Chunk(x, z));
        if (cells == null) {
          continue;
        }
        for (var cell : cells) {
          if ((count++ & 31) == 0) {
            budget.check();
          }
          double dx = distance(center.getX(), cell.x()),
              dy = distance(center.getY(), cell.y()),
              dz = distance(center.getZ(), cell.z());
          if (dx * dx + dy * dy + dz * dz <= padding * padding) {
            return false;
          }
        }
      }
    }
    return true;
  }

  private static double distance(double center, int block) {
    return Math.max(0, Math.abs(center - (block + 0.5)) - 0.5);
  }

  private final boolean tcc;

  SectionIndex(boolean tcc) {
    this.tcc = tcc;
  }

  boolean tcc() {
    return tcc;
  }

  int size() {
    return order.size();
  }

  double length() {
    return length;
  }

  Piece at(int index) {
    return order.get(index);
  }

  private static IntVector3 origin(RailBlockPos rail) {
    return new IntVector3(rail.x(), rail.y(), rail.z());
  }

  /** 直接用 TC 已持有的轨道原点取踏勘轨段，供本拍路径核验和车体投影共用。 */
  Optional<Piece> piece(IntVector3 origin) {
    return Optional.ofNullable(byRail.get(origin));
  }

  /** 直接用 TC 缓存键做交集，不给长区间的每个候选轨块创建坐标对象。 */
  boolean contains(IntVector3 origin) {
    return byRail.containsKey(origin);
  }

  Optional<Position> locate(RailBlockPos rail, RailPath actual, Vector world, Vector motion) {
    return piece(origin(rail)).flatMap(p -> p.locate(actual, world, motion));
  }

  /** 首尾只计到节点位置，内部一段按完整弧长计入；允许首段的起点在零里程之前。 */
  void add(
      RailBlockPos rail,
      RailPath path,
      boolean forward,
      double from,
      double to,
      Set<EdgeId> edges) {
    var origin = origin(rail);
    double total = path.getTotalDistance();
    if (!Double.isFinite(total)
        || total <= 0
        || !Double.isFinite(from)
        || !Double.isFinite(to)
        || Math.min(from, to) < -1e-5
        || Math.max(from, to) > total + 1e-5
        || (forward ? to < from : from < to)
        || order.size() >= 12288
        || byRail.containsKey(origin)) {
      throw new IllegalArgumentException("loop/geometry " + rail);
    }
    Piece piece =
        new Piece(
            rail,
            origin,
            path,
            forward,
            length - (forward ? from : total - from),
            Set.copyOf(edges));
    order.add(piece);
    byRail.put(origin, piece);
    length += Math.abs(to - from);
  }

  /** 反向重走时必须逐段同轨、反向且里程一致。 */
  void verifyReverse(int offset, RailBlockPos rail, RailPath path, boolean forward) {
    int i = size() - 1 - offset;
    if (i < 0 || !at(i).rail.equals(rail) || !at(i).path.equals(path) || at(i).forward == forward) {
      throw new IllegalArgumentException("reverse " + rail);
    }
  }
}
