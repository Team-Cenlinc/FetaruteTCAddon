package org.fetarute.fetaruteTCAddon.dispatcher.runtime.autoblock;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartGroupStore;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.controller.components.RailState;
import com.bergerkiller.bukkit.tc.signactions.SignActionType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsRailBlockAccess;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.drive.session.ManagedTrains;

/**
 * 每 tick 检查受管列车的车头是否越过自动闭塞点，越过时发一次车头 {@code MEMBER_ENTER} 牌子事件。
 *
 * <p>TCC 的一段轨道在 TrainCarts 眼里是一个轨道方块，车头在段内走动不会有方块变化事件，只能逐 tick 比较车头位置。闭塞点索引按生效图建，
 * 图换了就重建；没有闭塞点的世界直接跳过。车头位置取贴在轨道路径上的 {@code RailTracker} 状态，与建图量距离的口径一致。
 *
 * <p>只认锚点所属的那段轨道：锚点方块按位置反查得到唯一轨道段，车头最近经过的几个轨道方块里必须有它，平行股道上的列车不会误触发。
 * 触发面在锚点前方，车头触发时可能已经进了下一段，所以看的是最近几段而不只是本 tick 所在的一段。
 *
 * <p>越过时先对车头发 {@code MEMBER_ENTER}、再对编组发 {@code GROUP_ENTER}，与真牌子一致：调度层在 {@code GROUP_ENTER}
 * 里先按标签补建进度记录再记最后经过的节点，重启后第一次经过闭塞点也不会丢。
 */
public final class AutoBlockCrossingDetector implements Runnable {

  /** 车头最近经过的轨道方块记几个：触发面越过锚点后最多再跨过这么多段短轨道仍能认出所属段。 */
  static final int RECENT_RAILS = 4;

  /** 按区块找闭塞点时在本 tick 位移两端外扩的距离（格）：覆盖触发面前移与横向容差，闭塞点在区块边上时不漏。 */
  static final double SEARCH_MARGIN_BLOCKS =
      AutoBlockCrossing.TRIGGER_MARGIN_BLOCKS + AutoBlockCrossing.MAX_LATERAL_BLOCKS + 1.0;

  private final RailGraphService railGraphService;
  private final Map<UUID, WorldIndex> indexes = new HashMap<>();

  /** 上一 tick 各列车的车头；编组按对象身份区分（编组本身是车厢列表，equals 随车厢变化），每 tick 换一份。 */
  private Map<MinecartGroup, HeadSample> previousHeads = new IdentityHashMap<>();

  /** 同一类异常的告警间隔：每 tick 都会跑，出错时不刷屏。 */
  static final long FAILURE_LOG_INTERVAL_MILLIS = 60_000L;

  private final Consumer<String> warnLogger;
  private long lastFailureLogMillis = Long.MIN_VALUE;

  /** 与当前 TrainCarts 版本不兼容（链接错误）后停用：每 tick 都会再错一次，没有重试的意义。 */
  private boolean disabled;

  /**
   * @param warnLogger 出错时的告警出口（按 {@link #FAILURE_LOG_INTERVAL_MILLIS} 限频）
   */
  public AutoBlockCrossingDetector(RailGraphService railGraphService, Consumer<String> warnLogger) {
    this.railGraphService = Objects.requireNonNull(railGraphService, "railGraphService");
    this.warnLogger = warnLogger != null ? warnLogger : message -> {};
  }

  /**
   * 每 tick 的检查；单列车出错只跳过这一列，整体出错跳过这一 tick，与 TrainCarts 版本不兼容时停用。
   *
   * <p>漏判一次只会让"最后经过的节点"晚一点更新（偏保守），不能让异常每 tick 抛进调度器刷屏或打断别的列车。停用后列车越过闭塞点不再推进进度、
   * 占用要到下一个有名节点才释放，同样偏保守。
   */
  @Override
  public void run() {
    if (disabled) {
      return;
    }
    try {
      if (!refreshIndexes()) {
        previousHeads = new IdentityHashMap<>();
        return;
      }
      Map<MinecartGroup, HeadSample> heads = new IdentityHashMap<>();
      for (MinecartGroup group : MinecartGroupStore.getGroups()) {
        try {
          observe(group, heads);
        } catch (RuntimeException ex) {
          reportFailure("train", ex);
        }
      }
      previousHeads = heads;
    } catch (RuntimeException ex) {
      reportFailure("tick", ex);
    } catch (LinkageError error) {
      disabled = true;
      previousHeads = new IdentityHashMap<>();
      warnLogger.accept("自动闭塞点越过检测与当前 TrainCarts 版本不兼容，已停用（列车越过闭塞点不再推进进度，占用到下一个有名节点才释放）: " + error);
    }
  }

  /** 是否已因与 TrainCarts 版本不兼容而停用。 */
  boolean isDisabled() {
    return disabled;
  }

  private void reportFailure(String scope, RuntimeException ex) {
    long now = System.currentTimeMillis();
    if (lastFailureLogMillis != Long.MIN_VALUE
        && now - lastFailureLogMillis < FAILURE_LOG_INTERVAL_MILLIS) {
      return;
    }
    lastFailureLogMillis = now;
    warnLogger.accept("自动闭塞点越过检测出错（" + scope + "，已跳过）: " + ex);
  }

  /**
   * 按当前生效图更新各世界的闭塞点索引。
   *
   * @return 是否有任何世界存在闭塞点
   */
  private boolean refreshIndexes() {
    boolean any = false;
    for (World world : org.bukkit.Bukkit.getWorlds()) {
      RailGraph graph =
          railGraphService
              .getSnapshot(world)
              .map(RailGraphService.RailGraphSnapshot::graph)
              .orElse(null);
      WorldIndex index = indexes.get(world.getUID());
      if (graph == null) {
        indexes.remove(world.getUID());
        continue;
      }
      if (index == null || index.graph != graph) {
        index = WorldIndex.of(world, graph);
        indexes.put(world.getUID(), index);
      }
      any |= !index.anchorsByChunk.isEmpty();
    }
    return any;
  }

  private void observe(MinecartGroup group, Map<MinecartGroup, HeadSample> heads) {
    if (group == null || group.isEmpty() || !ManagedTrains.isFtaManaged(group.getProperties())) {
      return;
    }
    World world = group.getWorld();
    WorldIndex index = world == null ? null : indexes.get(world.getUID());
    MinecartMember<?> head = group.head();
    RailState state = head == null ? null : head.getRailTracker().getState();
    Block railBlock = state == null ? null : state.railBlock();
    if (index == null || index.anchorsByChunk.isEmpty() || railBlock == null) {
      return;
    }
    Location location = state.positionLocation();
    RailBlockPos rail = new RailBlockPos(railBlock.getX(), railBlock.getY(), railBlock.getZ());
    HeadSample previous = previousHeads.get(group);
    boolean sameWorld = previous != null && previous.worldId.equals(world.getUID());
    HeadSample current =
        new HeadSample(
            world.getUID(),
            location.toVector(),
            sameWorld ? withRecentRail(previous.recentRails, rail) : List.of(rail));
    heads.put(group, current);
    if (!sameWorld) {
      return;
    }
    for (Anchor anchor : index.near(previous.position, current.position)) {
      if (!AutoBlockCrossing.crossed(previous.position, current.position, anchor.center)) {
        continue;
      }
      Optional<RailBlockPos> piece = index.pieceOf(anchor);
      if (piece.isEmpty() || !current.recentRails.contains(piece.get())) {
        continue;
      }
      Block pieceBlock = world.getBlockAt(piece.get().x(), piece.get().y(), piece.get().z());
      AutoBlockSign sign = new AutoBlockSign(RailPiece.create(pieceBlock), anchor.nodeId);
      sign.executeEventForMember(SignActionType.MEMBER_ENTER, head);
      sign.executeEventForGroup(SignActionType.GROUP_ENTER, group);
    }
  }

  /**
   * 车头上一 tick 的位置，与最近经过的轨道方块（最新的在前，最多 {@link #RECENT_RAILS} 个）。
   *
   * @param recentRails 最近经过的、互不相同的轨道方块
   */
  private record HeadSample(UUID worldId, Vector position, List<RailBlockPos> recentRails) {
    HeadSample {
      recentRails = List.copyOf(recentRails);
    }
  }

  /**
   * 把本 tick 所在的轨道方块加进最近经过的列表：最新的在前、互不相同、最多 {@link #RECENT_RAILS} 个。
   *
   * @param recentRails 上一 tick 的列表
   * @param rail 本 tick 所在的轨道方块
   */
  static List<RailBlockPos> withRecentRail(List<RailBlockPos> recentRails, RailBlockPos rail) {
    if (!recentRails.isEmpty() && recentRails.get(0).equals(rail)) {
      return recentRails;
    }
    List<RailBlockPos> next = new ArrayList<>(RECENT_RAILS);
    next.add(rail);
    for (RailBlockPos earlier : recentRails) {
      if (next.size() >= RECENT_RAILS) {
        break;
      }
      if (!earlier.equals(rail)) {
        next.add(earlier);
      }
    }
    return List.copyOf(next);
  }

  /**
   * 本 tick 位移附近要查的区块：位移两端的包围盒外扩 {@link #SEARCH_MARGIN_BLOCKS} 后覆盖的全部区块。
   *
   * <p>触发面在锚点方块中心前方，锚点在区块最边上一排时，越过那一 tick 的车头可能前后都已在下一个区块。
   *
   * @return 区块坐标 {@code {chunkX, chunkZ}} 列表
   */
  static List<int[]> chunksNear(Vector previous, Vector current) {
    int minChunkX = floorChunk(Math.min(previous.getX(), current.getX()) - SEARCH_MARGIN_BLOCKS);
    int maxChunkX = floorChunk(Math.max(previous.getX(), current.getX()) + SEARCH_MARGIN_BLOCKS);
    int minChunkZ = floorChunk(Math.min(previous.getZ(), current.getZ()) - SEARCH_MARGIN_BLOCKS);
    int maxChunkZ = floorChunk(Math.max(previous.getZ(), current.getZ()) + SEARCH_MARGIN_BLOCKS);
    List<int[]> chunks = new ArrayList<>();
    for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
      for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
        chunks.add(new int[] {chunkX, chunkZ});
      }
    }
    return chunks;
  }

  private static int floorChunk(double coordinate) {
    return ((int) Math.floor(coordinate)) >> 4;
  }

  /** 一个闭塞点。 */
  private record Anchor(NodeId nodeId, RailBlockPos anchorBlock, Vector center) {}

  /** 一个世界的闭塞点索引：按区块分桶；所属轨道段在列车靠近时才反查，查到才缓存。 */
  private static final class WorldIndex {
    final RailGraph graph;
    final TrainCartsRailBlockAccess access;
    final Map<Long, List<Anchor>> anchorsByChunk;
    final Map<NodeId, RailBlockPos> pieces = new HashMap<>();

    private WorldIndex(
        RailGraph graph, TrainCartsRailBlockAccess access, Map<Long, List<Anchor>> anchorsByChunk) {
      this.graph = graph;
      this.access = access;
      this.anchorsByChunk = anchorsByChunk;
    }

    static WorldIndex of(World world, RailGraph graph) {
      Map<Long, List<Anchor>> byChunk = new HashMap<>();
      for (RailNode node : graph.nodes()) {
        if (node.type() != NodeType.AUTO_BLOCK) {
          continue;
        }
        Vector position = node.worldPosition();
        RailBlockPos block =
            new RailBlockPos(position.getBlockX(), position.getBlockY(), position.getBlockZ());
        byChunk
            .computeIfAbsent(chunkKey(block.x() >> 4, block.z() >> 4), ignored -> new ArrayList<>())
            .add(
                new Anchor(
                    node.id(), block, AutoBlockCrossing.center(block.x(), block.y(), block.z())));
      }
      return new WorldIndex(graph, new TrainCartsRailBlockAccess(world), byChunk);
    }

    /** 本 tick 位移附近区块里的闭塞点（见 {@link #chunksNear}）。 */
    List<Anchor> near(Vector previous, Vector current) {
      List<Anchor> anchors = new ArrayList<>();
      for (int[] chunk : chunksNear(previous, current)) {
        anchors.addAll(anchorsByChunk.getOrDefault(chunkKey(chunk[0], chunk[1]), List.of()));
      }
      return anchors;
    }

    /** 锚点所属轨道段；反查不唯一或区块未加载时为空，下次靠近再查（只缓存查到的结果）。 */
    Optional<RailBlockPos> pieceOf(Anchor anchor) {
      RailBlockPos cached = pieces.get(anchor.nodeId);
      if (cached != null) {
        return Optional.of(cached);
      }
      Optional<RailBlockPos> resolved = access.uniqueRailAtPosition(anchor.anchorBlock);
      resolved.ifPresent(piece -> pieces.put(anchor.nodeId, piece));
      return resolved;
    }

    private static long chunkKey(int chunkX, int chunkZ) {
      return ((long) chunkX << 32) ^ (chunkZ & 0xFFFFFFFFL);
    }
  }
}
