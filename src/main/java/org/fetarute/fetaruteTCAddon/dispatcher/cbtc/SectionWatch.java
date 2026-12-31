package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Rail;
import org.bukkit.entity.Minecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.vehicle.VehicleCreateEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;

/** 仅在核验和观察期间监听选区。事件只使本次预览失效，不撤销事件、不修改调度图或行车版本。 */
final class SectionWatch implements Listener {
  private record ChunkPos(int x, int z) {}

  private final World world;
  private final Set<ChunkPos> chunks = new HashSet<>();
  private final Set<RailBlockPos> watched = new HashSet<>();
  private final Map<RailBlockPos, Rail.Shape> rails = new HashMap<>();
  private final Set<RailBlockPos> pending = new HashSet<>();
  private final Map<ChunkPos, BitSet> columns = new HashMap<>();
  private static final int MAX_EVENTS_PER_TICK = 4096;
  private int localEvents;
  private long events;
  private long eventNanos;
  private long peakNanos;
  private boolean changed;
  private long membershipVersion;

  /** 生成和传送可能先于 TC 更新轨道成员表。只撤销这一帧，下一轮仍须重新采样。 */
  boolean unchanged(long expected) {
    return !changed && membershipVersion == expected;
  }

  /** 超时后不能补做轨形扫描。存在尚未核销的物理变化时，禁止沿用制动边界。 */
  boolean verified() {
    return !changed && pending.isEmpty();
  }

  long membershipVersion() {
    return membershipVersion;
  }

  private java.util.function.Predicate<Location> nearEndpoint = location -> false;

  /** 仅观察时关联选区端点，不扩大方块监听范围或访问区块。 */
  void observe(SectionIndex index) {
    nearEndpoint = index::nearEnd;
  }

  private boolean near(Location location) {
    return location != null
        && location.getWorld() == world
        && (chunks.contains(new ChunkPos(location.getBlockX() >> 4, location.getBlockZ() >> 4))
            || nearEndpoint.test(location));
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void created(VehicleCreateEvent event) {
    if (event.getVehicle() instanceof Minecart cart && near(cart.getLocation())) {
      membershipVersion++;
    }
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void teleport(EntityTeleportEvent event) {
    if (event.getEntity() instanceof Minecart && (near(event.getFrom()) || near(event.getTo()))) {
      membershipVersion++;
    }
  }

  long events() {
    return events;
  }

  long peakNanos() {
    return Math.max(peakNanos, eventNanos);
  }

  /** 事件开销发生在调度任务外。按相邻两次任务之间的累计值计入观察预算。 */
  long drainEventNanos() {
    long elapsed = eventNanos;
    peakNanos = Math.max(peakNanos, elapsed);
    eventNanos = 0;
    localEvents = 0;
    return elapsed;
  }

  /** 牌子可能在轨下多格或挂在相邻方块。只存水平列，免去物理事件里读取方块状态。 */
  void signColumns(RailBlockPos pos) {
    for (int x = pos.x() - 1; x <= pos.x() + 1; x++) {
      for (int z = pos.z() - 1; z <= pos.z() + 1; z++) {
        columns
            .computeIfAbsent(new ChunkPos(x >> 4, z >> 4), k -> new BitSet(256))
            .set(column(x, z));
      }
    }
  }

  private static int column(int x, int z) {
    return ((x & 15) << 4) | (z & 15);
  }

  SectionWatch(World world) {
    this.world = world;
  }

  /** 在 TC 反查牌子、邻轨和下一段之前检查可能读取的相邻列。只查询加载状态，不获取区块句柄。 */
  void guard(RailBlockPos pos, int radius) {
    checkChunks(pos, radius, true);
    watched.add(pos);
  }

  /** 轮检仍须确认会读取的所有邻区块都已加载，免去对监听集合的重复写入。 */
  void checkChunks(RailBlockPos pos, int radius, boolean register) {
    for (int x = (pos.x() - radius) >> 4; x <= ((pos.x() + radius) >> 4); x++) {
      for (int z = (pos.z() - radius) >> 4; z <= ((pos.z() + radius) >> 4); z++) {
        if (!world.isChunkLoaded(x, z)) {
          throw new IllegalArgumentException("unloaded @ " + pos + " chunk " + x + "," + z);
        }
        if (register) {
          chunks.add(new ChunkPos(x, z));
        }
      }
    }
  }

  void track(RailBlockPos pos, Rail.Shape shape) {
    // 邻轨轮检仍读实物形状，只有首次登记才需要展开周围九列。
    if (rails.put(pos, shape) == null) {
      signColumns(pos);
      watch(pos);
    }
  }

  void watch(RailBlockPos pos) {
    if (watched.add(pos)) {
      chunks.add(new ChunkPos(pos.x() >> 4, pos.z() >> 4));
    }
  }

  /** 物理事件可能只改变供电。延后至下一次读取前核对轨形，风暴时直接放弃会话。 */
  void validate(TrainObservations.Budget budget) {
    if (changed) {
      throw new IllegalStateException("track-changed");
    }
    if (pending.isEmpty()) {
      return;
    }
    for (var pos : pending) {
      budget.check();
      if (!world.isChunkLoaded(pos.x() >> 4, pos.z() >> 4)) {
        throw new IllegalStateException("unloaded @ " + pos);
      }
      if (shapeChanged(pos, world.getBlockAt(pos.x(), pos.y(), pos.z()))) {
        changed = true;
        throw new IllegalStateException("track-changed @ " + pos);
      }
    }
    budget.check();
    pending.clear();
  }

  boolean shapeChanged(RailBlockPos pos, Block block) {
    var expected = rails.get(pos);
    if (block.isEmpty()) {
      return expected != null;
    }
    var data = block.getBlockData();
    return data instanceof Rail rail ? rail.getShape() != expected : expected != null;
  }

  private void edit(Block block) {
    check(block, 0, 0, 0, false);
  }

  /** 非选区区块直接跳过。放置、拆除和活塞按整列保守失效，日常供电只核验已记录的轨形。 */
  private void check(Block block, int dx, int dy, int dz, boolean physics) {
    if (changed || block.getWorld() != world) {
      return;
    }
    int x = block.getX() + dx, z = block.getZ() + dz;
    var chunk = new ChunkPos(x >> 4, z >> 4);
    boolean nearby = chunks.contains(chunk);
    var mask = physics ? null : columns.get(chunk);
    if (!nearby && mask == null) {
      return;
    }
    var pos = new RailBlockPos(x, block.getY() + dy, z);
    boolean touchesRail = nearby && watched.contains(pos);
    if (!touchesRail && (mask == null || !mask.get(column(x, z)))) {
      return;
    }
    long start = System.nanoTime();
    if (++localEvents > MAX_EVENTS_PER_TICK) {
      changed = true;
      return;
    }
    if (physics) {
      pending.add(pos);
    }
    // 事件里已经能确认的拆轨或转向立即撤权。事件也可能先于实际更新，仍须在下次采样前复查。
    changed = !physics || pending.size() > 32 || shapeChanged(pos, block);
    events++;
    eventNanos += System.nanoTime() - start;
    if (eventNanos >= TrainObservations.Budget.LIMIT_NANOS) {
      changed = true;
    }
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void physics(BlockPhysicsEvent event) {
    check(event.getBlock(), 0, 0, 0, true);
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void unload(ChunkUnloadEvent event) {
    if (event.getWorld() == world
        && chunks.contains(new ChunkPos(event.getChunk().getX(), event.getChunk().getZ()))) {
      changed = true;
    }
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void place(BlockPlaceEvent event) {
    edit(event.getBlock());
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void remove(BlockBreakEvent event) {
    edit(event.getBlock());
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void sign(SignChangeEvent event) {
    edit(event.getBlock());
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void entity(EntityChangeBlockEvent event) {
    edit(event.getBlock());
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void explode(BlockExplodeEvent event) {
    event.blockList().forEach(this::edit);
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void explode(EntityExplodeEvent event) {
    event.blockList().forEach(this::edit);
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void extend(BlockPistonExtendEvent event) {
    for (Block block : event.getBlocks()) {
      edit(block);
      editDestination(block, event.getDirection());
    }
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void retract(BlockPistonRetractEvent event) {
    for (Block block : event.getBlocks()) {
      edit(block);
      editDestination(block, event.getDirection());
    }
  }

  private void editDestination(Block block, org.bukkit.block.BlockFace face) {
    check(block, face.getModX(), face.getModY(), face.getModZ(), false);
  }
}
