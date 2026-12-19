package org.fetarute.fetaruteTCAddon.dispatcher.runtime.control;

import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.controller.components.RailState;
import com.bergerkiller.bukkit.tc.utils.TrackWalkingPoint;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsAutoBlockTrackProbe;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsRailBlockAccess;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.autoblock.AutoBlockApproach;

/**
 * 车头沿轨道到下一节点还有多远：从车头所在的轨道段一段段往前走，走到下一节点所在的那段轨道为止。
 *
 * <p>自动闭塞点记的是锚点方块，不是轨道方块，车头永远不会“在节点的轨道上”，只能从车头一路走过去。到达的口径：自动闭塞点量到锚点方块的入口，在越点检测的判定线之前，红灯时车停在闭塞点前（见
 * {@link AutoBlockApproach}）；有名节点量到节点所在的点（与 {@link StopAlignment#walkToNodeOnRail} 相同）。
 *
 * <p>每 tick 每列车都要量，所以按段缓存：一段轨道沿某个方向走出去以后，出口到节点还有多远只取决于轨道本身，与哪列车、车头在这段的哪里都无关。
 * 一次走完把途经各段的尾程都记下，车头进了下一段直接取用；量不出的也记下，不每次重走。缓存过一会儿就作废，改轨、扳道后不会一直沿用旧值。
 *
 * <p>只在状态副本上走，不动列车；不进未加载的区块。量不出（走不到、超出上限、坐标跳变、路径定位不唯一等）时为空，调用方退回按坐标估算。
 */
final class AlongTrackDistance {

  /** 最多走多少段轨道：普通轨道一格一段，防止长线或环线耗尽主线程。 */
  static final int MAX_PIECES = 256;

  /** 仅容纳区间里程取整与锚点方块内的偏差。放宽到半条连接会把小环线绕回目标的里程当成剩余距离。 */
  static final double WALK_SLACK_BLOCKS = 2.0;

  /** 最远走多远（格）：再远的不量，退回估算（这么远时剩余距离还用不到刹车上）。 */
  static final double MAX_WALK_BLOCKS = 2048.0;

  /** 缓存多久作废。 */
  static final long CACHE_TTL_NANOS = TimeUnit.SECONDS.toNanos(2);

  /** 缓存最多记多少条，满时只淘汰最久未访问的一条。 */
  static final int MAX_CACHE_ENTRIES = 4096;

  /** 量自动闭塞点前先沿路径挪这么一小步（格）再定位：刚走进一段轨道时恰在路径端点上，投影可能因浮点误差落在线段外。挪的这点距离加回去，不影响结果。 */
  static final double LOCATE_NUDGE_BLOCKS = 0.01;

  /** 走进下一段时位置跳了超过这么远（格）就当轨道不连续，不用这次的结果。 */
  static final double MAX_JUMP_BLOCKS = 0.25;

  /** 一段轨道走不出这么远（格）算没走动。 */
  static final double STALL_BLOCKS = 1.0e-6;

  /** 接连多少段没走动就不走了。 */
  static final int MAX_STALLED_PIECES = 4;

  /** 出口位置按 1/64 格取整作缓存键：同一出口每次算出来都一样，取整只防浮点尾数。 */
  private static final double EXIT_GRID = 64.0;

  /** 量距期间持有同一份缓存。换图后，尚未结束的旧量距只能写回已经摘下的缓存。 */
  static final class WorldCache {
    final TimedCache<TailKey, Double> tails = new TimedCache<>(System::nanoTime);

    final TimedCache<Target, Optional<RailBlockPos>> targetRails =
        new TimedCache<>(System::nanoTime);
  }

  private static final java.util.concurrent.ConcurrentMap<UUID, WorldCache> CACHES =
      new java.util.concurrent.ConcurrentHashMap<>();

  static void invalidate(UUID world) {
    CACHES.remove(world);
  }

  static WorldCache cache(UUID world) {
    return CACHES.computeIfAbsent(world, ignored -> new WorldCache());
  }

  private AlongTrackDistance() {}

  /**
   * 下一节点在轨道上落在哪。
   *
   * @param world 所在世界
   * @param autoBlock 自动闭塞点（按锚点方块）；否则是有名节点（按节点的轨道方块）
   * @param block 锚点方块或节点的轨道方块
   */
  record Target(UUID world, boolean autoBlock, RailBlockPos block) {}

  /** 一段轨道沿某个方向走出去的出口：所在轨道方块与出口位置。 */
  record Exit(RailBlockPos rail, long x, long y, long z) {
    static Exit of(RailBlockPos rail, double x, double y, double z) {
      return new Exit(
          rail, Math.round(x * EXIT_GRID), Math.round(y * EXIT_GRID), Math.round(z * EXIT_GRID));
    }
  }

  /** 尾程缓存的键：从这个出口走到这个目标。值是出口到目标的距离（格），{@code NaN} 表示量不出。 */
  record TailKey(Target target, Exit exit) {}

  /**
   * 量车头沿轨道到下一节点的距离。
   *
   * @param head 车头的轨道状态（不改动它）
   * @param node 下一节点
   * @param edgeLengthBlocks 当前区间长度，走的上限按它定；不为正时不量
   * @return 沿轨道的距离（格）；量不出为空
   */
  static OptionalDouble toNode(RailState head, RailNode node, long edgeLengthBlocks) {
    double limit = walkLimit(edgeLengthBlocks);
    if (!(limit > 0.0) || head == null || node == null) {
      return OptionalDouble.empty();
    }
    World world = head.railWorld();
    Vector position = node.worldPosition();
    if (world == null || !isFinite(position)) {
      return OptionalDouble.empty();
    }
    Target target =
        new Target(
            world.getUID(),
            node.type() == NodeType.AUTO_BLOCK,
            new RailBlockPos(position.getBlockX(), position.getBlockY(), position.getBlockZ()));
    WorldCache cache = cache(target.world());
    Optional<RailBlockPos> targetRail = targetRail(world, target, cache);
    if (targetRail.isEmpty()) {
      return OptionalDouble.empty();
    }
    return measure(new TrackPieces(head, target), target, targetRail.get(), limit, cache.tails);
  }

  /**
   * 最多走多远：区间长度加上 {@link #WALK_SLACK_BLOCKS}，不超过 {@link #MAX_WALK_BLOCKS}。
   *
   * @return 区间长度不为正时为 0（不量）
   */
  static double walkLimit(long edgeLengthBlocks) {
    if (edgeLengthBlocks <= 0L) {
      return 0.0;
    }
    return Math.min(MAX_WALK_BLOCKS, edgeLengthBlocks + WALK_SLACK_BLOCKS);
  }

  /** 沿轨道一段段往前走的那几步：单独成接口，走法与缓存才测得了。 */
  interface Pieces {

    /**
     * @return 现在所在的轨道方块
     */
    RailBlockPos rail();

    /** 当前段有多个可选出口，现场扳向不能证明本车选路。 */
    boolean atJunction();

    /**
     * 现在所在的就是目标那段轨道：沿轨道到目标还有多远。
     *
     * @param headPiece 是车头起步的那一段
     * @return 已越过为 0；量不出为空
     */
    OptionalDouble toTarget(boolean headPiece);

    /**
     * 沿行进方向到这段轨道尽头还有多远；之后 {@link #exit()} 与 {@link #advance()} 用的就是这个尽头。
     *
     * @return 量不出为 {@code NaN}
     */
    double toEnd();

    /** 这段轨道的出口；先调 {@link #toEnd()}。 */
    Exit exit();

    /**
     * 走进下一段轨道；先调 {@link #toEnd()}。
     *
     * @return 出口外的区块已加载、有下一段、走过去的路程与 {@link #toEnd()} 一致且位置没有跳变时为 true
     */
    boolean advance();
  }

  /**
   * 从车头所在的轨道段走到目标那段，量出沿轨道的距离，并把途经各段出口的尾程记进缓存。
   *
   * @param walk 从车头所在的位置出发
   * @param target 目标
   * @param targetRail 目标所在的那段轨道
   * @param limit 最远走多远（格），超过时为空
   * @param tails 尾程缓存
   * @return 沿轨道的距离（格）；量不出或超过 {@code limit} 时为空
   */
  static OptionalDouble measure(
      Pieces walk,
      Target target,
      RailBlockPos targetRail,
      double limit,
      TimedCache<TailKey, Double> tails) {
    if (targetRail.equals(walk.rail())) {
      return within(walk.toTarget(true), limit);
    }
    double toEnd = walk.toEnd();
    if (!isDistance(toEnd)) {
      return OptionalDouble.empty();
    }
    TailKey headKey = new TailKey(target, walk.exit());
    Double cached = tails.get(headKey);
    if (cached != null) {
      return cached.isNaN()
          ? OptionalDouble.empty()
          : within(OptionalDouble.of(toEnd + cached), limit);
    }
    // 途经各段的出口，以及从车头走到该出口的路程
    List<TailKey> exits = new ArrayList<>();
    List<Double> walkedAtExit = new ArrayList<>();
    exits.add(headKey);
    walkedAtExit.add(toEnd);
    double walked = toEnd;
    int stalled = 0;
    for (int piece = 1; piece < MAX_PIECES && walked <= limit; piece++) {
      if (!walk.advance()) {
        break;
      }
      // 允许量到目标道岔本身，但不能把它的当前路径记成固定尾程。
      boolean junction = walk.atJunction();
      if (targetRail.equals(walk.rail())) {
        OptionalDouble last = walk.toTarget(false);
        if (last.isEmpty() || !isDistance(last.getAsDouble())) {
          return OptionalDouble.empty();
        }
        double total = walked + last.getAsDouble();
        return junction
            ? within(OptionalDouble.of(total), limit)
            : remember(tails, exits, walkedAtExit, total, limit);
      }
      if (junction) {
        return OptionalDouble.empty();
      }
      double end = walk.toEnd();
      if (!isDistance(end)) {
        break;
      }
      // 接连几段都走不动：原地打转，再走 TrainCarts 会报卡死
      stalled = end > STALL_BLOCKS ? 0 : stalled + 1;
      if (stalled > MAX_STALLED_PIECES) {
        break;
      }
      TailKey key = new TailKey(target, walk.exit());
      Double known = tails.get(key);
      if (known != null) {
        if (known.isNaN()) {
          break;
        }
        return remember(tails, exits, walkedAtExit, walked + end + known, limit);
      }
      walked += end;
      exits.add(key);
      walkedAtExit.add(walked);
    }
    if (walked <= limit) {
      tails.put(headKey, Double.NaN);
    }
    return OptionalDouble.empty();
  }

  /** 把途经各段出口到目标的尾程记下（与量时的上限无关，只是轨道本身的长度）。 */
  private static OptionalDouble remember(
      TimedCache<TailKey, Double> tails,
      List<TailKey> exits,
      List<Double> walkedAtExit,
      double total,
      double limit) {
    for (int index = 0; index < exits.size(); index++) {
      tails.put(exits.get(index), Math.max(0.0, total - walkedAtExit.get(index)));
    }
    return within(OptionalDouble.of(total), limit);
  }

  private static OptionalDouble within(OptionalDouble distance, double limit) {
    return distance.isPresent()
            && isDistance(distance.getAsDouble())
            && distance.getAsDouble() <= limit
        ? distance
        : OptionalDouble.empty();
  }

  private static boolean isDistance(double value) {
    return Double.isFinite(value) && value >= 0.0;
  }

  private static boolean isFinite(Vector vector) {
    return vector != null
        && Double.isFinite(vector.getX())
        && Double.isFinite(vector.getY())
        && Double.isFinite(vector.getZ());
  }

  /** 目标所在的那段轨道，按 {@link #CACHE_TTL_NANOS} 缓存（区块未加载等量不出的也缓存，过期再查）。 */
  private static Optional<RailBlockPos> targetRail(World world, Target target, WorldCache cache) {
    Optional<RailBlockPos> cached = cache.targetRails.get(target);
    if (cached != null) {
      return cached;
    }
    Optional<RailBlockPos> resolved = resolveTargetRail(world, target);
    cache.targetRails.put(target, resolved);
    return resolved;
  }

  /**
   * 目标所在的那段轨道：自动闭塞点与越点检测一样，按锚点方块反查唯一的轨道段；有名节点只认节点方块本身就是 TCC 轨道段的（普通轨道的牌子节点记的是牌子方块，不量）。
   *
   * @return 区块未加载、反查不唯一或不是 TCC 轨道时为空
   */
  private static Optional<RailBlockPos> resolveTargetRail(World world, Target target) {
    RailBlockPos block = target.block();
    if (!world.isChunkLoaded(block.x() >> 4, block.z() >> 4)) {
      return Optional.empty();
    }
    if (target.autoBlock()) {
      return new TrainCartsRailBlockAccess(world).uniqueRailAtPosition(block);
    }
    RailPiece piece = RailPiece.create(world.getBlockAt(block.x(), block.y(), block.z()));
    if (!TrainCartsAutoBlockTrackProbe.isTcc(piece)) {
      return Optional.empty();
    }
    Block rail = piece.block();
    return rail != null
            && rail.getX() == block.x()
            && rail.getY() == block.y()
            && rail.getZ() == block.z()
        ? Optional.of(block)
        : Optional.empty();
  }

  /** 用 TrainCarts 的 {@link TrackWalkingPoint} 在状态副本上一段段往前走，不动列车本身。 */
  static final class TrackPieces implements Pieces {

    private final TrackWalkingPoint walker;
    private final Target target;
    private RailState end;
    private double endDistance = Double.NaN;

    TrackPieces(RailState head, Target target) {
      this.walker = new TrackWalkingPoint(head.clone());
      // 第一次 moveFull 默认原地不动；起点这一段已经由调用方看过
      this.walker.skipFirst();
      this.target = Objects.requireNonNull(target, "target");
    }

    @Override
    public RailBlockPos rail() {
      Block block = walker.state.railBlock();
      return new RailBlockPos(block.getX(), block.getY(), block.getZ());
    }

    @Override
    public boolean atJunction() {
      return walker.state.railPiece().getJunctions().size() > 2;
    }

    @Override
    public OptionalDouble toTarget(boolean headPiece) {
      if (target.autoBlock()) {
        return toAnchorEntry();
      }
      // 前段已由 measure 累加。无论 TC 是否自行清零，都只取最后一段的里程。
      walker.movedTotal = 0.0;
      if (StopAlignment.walkToNodeOnRail(walker, walker.state.railBlock())) {
        return OptionalDouble.of(walker.movedTotal);
      }
      // 车头就在节点那段轨道上却走不到节点：已过节点
      return headPiece ? OptionalDouble.of(0.0) : OptionalDouble.empty();
    }

    /**
     * 自动闭塞点：量到锚点方块的入口（在越点判定线之前，见 {@link AutoBlockApproach}）。先挪一小步再定位（见 {@link
     * #LOCATE_NUDGE_BLOCKS}），挪的距离加回去。
     */
    private OptionalDouble toAnchorEntry() {
      RailPath path = walker.currentRailPath;
      RailState probe = walker.state.clone();
      double nudged = path.move(probe, LOCATE_NUDGE_BLOCKS);
      if (!isDistance(nudged)) {
        return OptionalDouble.empty();
      }
      OptionalDouble rest =
          AutoBlockApproach.toAnchorEntry(
              path,
              rail(),
              probe.positionLocation().toVector(),
              probe.motionVector(),
              target.block());
      return rest.isPresent() ? OptionalDouble.of(nudged + rest.getAsDouble()) : rest;
    }

    @Override
    public double toEnd() {
      end = walker.state.clone();
      endDistance = walker.currentRailPath.move(end, Double.MAX_VALUE);
      return endDistance;
    }

    @Override
    public Exit exit() {
      RailPath.Position position = end.position();
      return Exit.of(rail(), position.posX, position.posY, position.posZ);
    }

    @Override
    public boolean advance() {
      RailState exit = end;
      end = null;
      if (exit == null || !nextChunkLoaded(exit)) {
        return false;
      }
      double before = walker.movedTotal;
      if (!walker.moveFull()) {
        return false;
      }
      double moved = walker.movedTotal - before;
      RailPath.Position from = exit.position();
      RailPath.Position to = walker.state.position();
      double dx = to.posX - from.posX;
      double dy = to.posY - from.posY;
      double dz = to.posZ - from.posZ;
      // moveFull 走的就是 toEnd 那一段；路程对不上或换段时位置跳了，说明轨道不连续，不能当连续路程
      return Double.isFinite(moved)
          && Math.abs(moved - endDistance) <= 1.0e-4
          && Math.sqrt(dx * dx + dy * dy + dz * dz) <= MAX_JUMP_BLOCKS;
    }

    /** 出口外的下一个位置所在区块已加载：检查的位置与 TrainCarts 换段前的 smallAdvance 一致。 */
    private static boolean nextChunkLoaded(RailState exit) {
      RailPath.Position next = exit.position().clone();
      next.smallAdvance();
      World world = exit.railWorld();
      return world != null
          && world.isChunkLoaded(
              ((int) Math.floor(next.posX)) >> 4, ((int) Math.floor(next.posZ)) >> 4);
    }
  }

  /** 带过期的缓存；按调用方给的时钟算过期，测试可换时钟。线程安全。 */
  static final class TimedCache<K, V> {

    private record Timed<T>(T value, long expiresAt) {}

    private final LongSupplier clock;
    private final LinkedHashMap<K, Timed<V>> entries = new LinkedHashMap<>(16, 0.75f, true);

    TimedCache(LongSupplier clock) {
      this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * @return 缓存的值；没有或已过期为 {@code null}
     */
    synchronized V get(K key) {
      Timed<V> timed = entries.get(key);
      if (timed == null) {
        return null;
      }
      if (clock.getAsLong() - timed.expiresAt() >= 0L) {
        entries.remove(key);
        return null;
      }
      return timed.value();
    }

    synchronized void put(K key, V value) {
      long now = clock.getAsLong();
      if (entries.size() >= MAX_CACHE_ENTRIES && !entries.containsKey(key)) {
        entries.pollFirstEntry();
      }
      entries.put(key, new Timed<>(value, now + CACHE_TTL_NANOS));
    }

    synchronized int size() {
      return entries.size();
    }
  }
}
