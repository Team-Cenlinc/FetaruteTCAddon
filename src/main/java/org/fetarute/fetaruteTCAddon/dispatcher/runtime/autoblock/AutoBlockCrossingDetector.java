package org.fetarute.fetaruteTCAddon.dispatcher.runtime.autoblock;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartGroupStore;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.controller.components.RailState;
import com.bergerkiller.bukkit.tc.signactions.SignActionType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsRailBlockAccess;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.drive.session.ManagedTrains;

/**
 * 逐 tick 依据真实轨道路径证明车头越过自动闭塞点，再发送与真牌子相同的进入事件。
 *
 * <p>车头由 RailTracker 采样并唯一投影到 RailPath；跨段通过状态副本重走 TrainCarts
 * 轨道证明连续性。锚点所属轨道必须唯一，且实际经过的路径必须越过锚点方块的全部可能里程。 急弯、回头、自交与邻近股道不能用直线位移或最近轨道列表替代这些证据。
 *
 * <p>采样绑定世界索引对象与车头身份。生效图或构建时间改变、图撤回、世界卸载、采样异常均打断历史，不能把新图首个位置与旧图位置拼接。
 *
 * <p>事件按本 tick 的实际行进顺序发送，先 MEMBER_ENTER 再 GROUP_ENTER；证据不足时不推进，尾部占用保守保留至后续可证明的节点。
 */
public final class AutoBlockCrossingDetector implements Runnable {

  /** 包含弯道可能偏离 tick 端点直线的距离，以及锚点方块的宽度。 */
  static final double SEARCH_MARGIN_BLOCKS = AutoBlockCrossing.MAX_STEP_BLOCKS + 1.0;

  /** 同类异常限频，避免逐 tick 刷屏。 */
  static final long FAILURE_LOG_INTERVAL_MILLIS = 60_000L;

  private final RailGraphService railGraphService;
  private final Map<UUID, WorldIndex> indexes = new HashMap<>();
  private final Consumer<String> warnLogger;

  /** 编组按对象身份区分；其 equals 随车厢列表变化，不能用于历史键。 */
  private Map<MinecartGroup, HeadSample> previousHeads = new IdentityHashMap<>();

  private long lastFailureLogMillis = Long.MIN_VALUE;
  private boolean disabled;
  private long ticks;
  private long crossings;
  private long unprovenTraversals;
  private long unlocatedSamples;
  private long failures;
  private Failure lastFailure;

  /** 最近异常信息；独立于日志限频，避免两次故障只记为一次。 */
  public record Failure(Instant at, String scope, String message) {}

  /** 累计值自本次检测器初始化开始；无法证明越点次数不等于漏过的虚拟点数。 */
  public record Diagnostics(
      boolean disabled,
      int worlds,
      int anchors,
      long ticks,
      long crossings,
      long unprovenTraversals,
      long unlocatedSamples,
      long failures,
      Optional<Failure> lastFailure) {}

  /** 只读取已维护的计数，不扫描列车或重新执行轨道证明。 */
  public Diagnostics diagnostics() {
    return new Diagnostics(
        disabled,
        indexes.size(),
        indexes.values().stream().mapToInt(index -> index.anchorCount()).sum(),
        ticks,
        crossings,
        unprovenTraversals,
        unlocatedSamples,
        failures,
        Optional.ofNullable(lastFailure));
  }

  /**
   * @param railGraphService 生效图来源
   * @param warnLogger 按 {@link #FAILURE_LOG_INTERVAL_MILLIS} 限频的告警出口
   */
  public AutoBlockCrossingDetector(RailGraphService railGraphService, Consumer<String> warnLogger) {
    this.railGraphService = Objects.requireNonNull(railGraphService, "railGraphService");
    this.warnLogger = warnLogger != null ? warnLogger : message -> {};
  }

  /**
   * 检查受管列车；单车异常丢弃该车样本，整 tick 异常丢弃全部历史。
   *
   * <p>与 TC ABI 不兼容时停用。漏判只会让节点推进与占用释放延后，不允许拿跨异常窗口的样本补判。
   */
  @Override
  public void run() {
    if (disabled) {
      return;
    }
    ticks++;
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
          heads.remove(group);
          reportFailure("train", ex);
        }
      }
      previousHeads = heads;
    } catch (RuntimeException ex) {
      previousHeads = new IdentityHashMap<>();
      reportFailure("tick", ex);
    } catch (LinkageError error) {
      failures++;
      lastFailure = new Failure(Instant.now(), "compatibility", error.toString());
      disabled = true;
      previousHeads = new IdentityHashMap<>();
      warnLogger.accept("自动闭塞点越过检测与当前 TrainCarts 版本不兼容，已停用（列车越过闭塞点不再推进进度，占用到下一个有名节点才释放）: " + error);
    }
  }

  /** 是否已因 TC ABI 不兼容而停用。 */
  boolean isDisabled() {
    return disabled;
  }

  private void reportFailure(String scope, RuntimeException ex) {
    failures++;
    lastFailure = new Failure(Instant.now(), scope, ex.toString());
    long now = System.currentTimeMillis();
    if (lastFailureLogMillis != Long.MIN_VALUE
        && now - lastFailureLogMillis < FAILURE_LOG_INTERVAL_MILLIS) {
      return;
    }
    lastFailureLogMillis = now;
    warnLogger.accept("自动闭塞点越过检测出错（" + scope + "，已跳过）: " + ex);
  }

  /** 新图创建独立索引代次，撤图或卸载世界则删除旧代次。 */
  private boolean refreshIndexes() {
    boolean any = false;
    Set<UUID> loaded = new HashSet<>();
    for (World world : org.bukkit.Bukkit.getWorlds()) {
      UUID worldId = world.getUID();
      loaded.add(worldId);
      RailGraphService.RailGraphSnapshot snapshot =
          railGraphService.getSnapshot(world).orElse(null);
      WorldIndex index = indexes.get(worldId);
      if (snapshot == null) {
        indexes.remove(worldId);
        continue;
      }
      if (index == null || !index.matches(snapshot)) {
        index = WorldIndex.of(world, snapshot);
        indexes.put(worldId, index);
      }
      any |= !index.anchorsByChunk.isEmpty();
    }
    indexes.keySet().retainAll(loaded);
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
    Vector position = state.positionLocation().toVector();
    RailPath path = state.loadRailLogic().getPath();
    RailBlockPos rail = new RailBlockPos(railBlock.getX(), railBlock.getY(), railBlock.getZ());
    OptionalDouble distance = AutoBlockCrossing.locate(path, rail, position);
    if (distance.isEmpty()) {
      unlocatedSamples++;
      return;
    }
    HeadSample current =
        new HeadSample(
            index,
            head,
            position,
            new AutoBlockTraversal.Sample(path, rail, distance.getAsDouble(), state.clone()));
    heads.put(group, current);
    HeadSample previous = previousHeads.get(group);
    if (previous == null || previous.index != index || previous.head != head) {
      return;
    }
    // 先按区块查附近有没有锚点，再做路径证明：证明要沿轨道往两个方向各走一遍，普通轨道上车头几乎每 tick 都换方块。
    // 证明只接受沿轨道不超过 MAX_STEP_BLOCKS 的连续路径，路径上的点都落在端点包围盒外扩 SEARCH_MARGIN_BLOCKS 的范围里，
    // 所以附近没有锚点时不可能漏判。
    List<Anchor> nearby = index.near(previous.position, current.position);
    if (nearby.isEmpty()) {
      return;
    }
    Optional<List<AutoBlockTraversal.Passage>> passages =
        AutoBlockTraversal.between(previous.sample, current.sample);
    if (passages.isEmpty()) {
      unprovenTraversals++;
      return;
    }
    List<CrossedAnchor> crossed = new ArrayList<>();
    for (Anchor anchor : nearby) {
      Optional<RailBlockPos> piece = index.pieceOf(anchor);
      if (piece.isEmpty()) {
        continue;
      }
      for (AutoBlockTraversal.Passage passage : passages.orElseThrow()) {
        if (!piece.orElseThrow().equals(passage.rail())) {
          continue;
        }
        Optional<AutoBlockCrossing.AnchorRange> range =
            index.ranges.rangeOf(anchor.nodeId, anchor.anchorBlock, passage.path(), passage.rail());
        OptionalDouble crossing =
            range.isPresent()
                ? AutoBlockCrossing.crossingDistance(
                    range.orElseThrow(), passage.from(), passage.to())
                : OptionalDouble.empty();
        if (crossing.isPresent()) {
          crossed.add(
              new CrossedAnchor(
                  anchor, piece.orElseThrow(), passage.before() + crossing.getAsDouble()));
          break;
        }
      }
    }
    crossed.sort(Comparator.comparingDouble(CrossedAnchor::distance));
    Set<EdgeId> unchecked =
        crossed.isEmpty() ? Set.of() : railGraphService.trackGeometryBlockedEdges(world.getUID());
    for (CrossedAnchor crossing : crossed) {
      if (index.graph.edgesFrom(crossing.anchor.nodeId).stream()
          .anyMatch(edge -> unchecked.contains(edge.id()))) {
        continue;
      }
      if (!index.matches(railGraphService.getSnapshot(world).orElse(null))) {
        heads.remove(group);
        return;
      }
      RailBlockPos piece = crossing.piece;
      Block block = world.getBlockAt(piece.x(), piece.y(), piece.z());
      AutoBlockSign sign = new AutoBlockSign(RailPiece.create(block), crossing.anchor.nodeId);
      sign.executeEventForMember(SignActionType.MEMBER_ENTER, head);
      sign.executeEventForGroup(SignActionType.GROUP_ENTER, group);
      crossings++;
    }
  }

  /** 只允许同代次、同车头的连续样本组成越点证据。 */
  private record HeadSample(
      WorldIndex index,
      MinecartMember<?> head,
      Vector position,
      AutoBlockTraversal.Sample sample) {}

  private record CrossedAnchor(Anchor anchor, RailBlockPos piece, double distance) {}

  /** tick 端点包围盒外扩轨道距离上限，涵盖急弯上可能经过的锚点。 */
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

  private record Anchor(NodeId nodeId, RailBlockPos anchorBlock) {}

  /** 一个世界的图代次：缓存不得越过图激活边界。 */
  private static final class WorldIndex {
    private int anchorCount() {
      return anchorsByChunk.values().stream().mapToInt(List::size).sum();
    }

    final RailGraph graph;
    final Instant builtAt;
    final TrainCartsRailBlockAccess access;
    final Map<Long, List<Anchor>> anchorsByChunk;
    final Map<NodeId, RailBlockPos> pieces = new HashMap<>();
    final AnchorRangeCache ranges = new AnchorRangeCache();

    private WorldIndex(
        RailGraphService.RailGraphSnapshot snapshot,
        TrainCartsRailBlockAccess access,
        Map<Long, List<Anchor>> anchorsByChunk) {
      this.graph = snapshot.graph();
      this.builtAt = snapshot.builtAt();
      this.access = access;
      this.anchorsByChunk = anchorsByChunk;
    }

    boolean matches(RailGraphService.RailGraphSnapshot snapshot) {
      return snapshot != null && graph == snapshot.graph() && builtAt.equals(snapshot.builtAt());
    }

    static WorldIndex of(World world, RailGraphService.RailGraphSnapshot snapshot) {
      Map<Long, List<Anchor>> byChunk = new HashMap<>();
      for (RailNode node : snapshot.graph().nodes()) {
        if (node.type() != NodeType.AUTO_BLOCK) {
          continue;
        }
        Vector position = node.worldPosition();
        RailBlockPos block =
            new RailBlockPos(position.getBlockX(), position.getBlockY(), position.getBlockZ());
        byChunk
            .computeIfAbsent(chunkKey(block.x() >> 4, block.z() >> 4), ignored -> new ArrayList<>())
            .add(new Anchor(node.id(), block));
      }
      return new WorldIndex(snapshot, new TrainCartsRailBlockAccess(world), byChunk);
    }

    List<Anchor> near(Vector previous, Vector current) {
      List<Anchor> anchors = new ArrayList<>();
      for (int[] chunk : chunksNear(previous, current)) {
        anchors.addAll(anchorsByChunk.getOrDefault(chunkKey(chunk[0], chunk[1]), List.of()));
      }
      return anchors;
    }

    /** 所属轨道反查不唯一或区块未加载时不缓存失败，下次再查。 */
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
