package org.fetarute.fetaruteTCAddon.dispatcher.graph.build;

import com.bergerkiller.bukkit.common.utils.ChunkUtil;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.rails.RailLookup;
import com.bergerkiller.bukkit.tc.rails.RailLookup.TrackedSign;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.plugin.Plugin;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockAccess;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.GraphSignParsers;

/**
 * 从一组起始轨道锚点出发，沿轨道连通性扩展，并在触达的区块内增量扫描节点牌子。
 *
 * <p>节点来源：
 *
 * <ul>
 *   <li>本插件节点牌子：waypoint/autostation/depot
 *   <li>TrainCarts 节点牌子：switcher（用于把道岔牌子纳入图）
 * </ul>
 *
 * <p>该会话默认不会主动加载区块；未加载区块会被视为不可达，因此探索范围等同于“已加载且连通”的轨道区域。
 *
 * <p>当启用 {@link ChunkLoadOptions} 后，会在“沿轨道扩张”的过程中按需异步加载相邻区块（不会随便扩张）。
 *
 * <p>再开启 {@link #loadPassThroughChunks} 时，TCC 长连接中段途经的区块也加载并挂票留到区间探索：自动闭塞锚点按位置反查轨道段要求区块已加载。
 * 这些区块排在沿轨道扩张之后、只用剩下的配额，不扫牌子，加载不了也不算暂停或失败（只是那段少切闭塞点）。
 */
public final class ConnectedRailNodeDiscoverySession {

  private final World world;
  private final UUID worldId;
  private final RailBlockAccess access;
  private final Consumer<String> debugLogger;
  private final DuplicateNodeIdCollector duplicateCollector = new DuplicateNodeIdCollector();

  private final ArrayDeque<RailBlockPos> railQueue = new ArrayDeque<>();
  private final Set<RailBlockPos> visitedRails = new HashSet<>();

  private final ArrayDeque<Chunk> chunkQueue = new ArrayDeque<>();
  private final Set<Long> queuedChunkKeys = new HashSet<>();

  private ChunkLoadOptions chunkLoadOptions = ChunkLoadOptions.disabled();
  private int chunkBudgetRemaining;
  private Plugin ticketPlugin;

  private final ArrayDeque<Long> chunkLoadQueue = new ArrayDeque<>();
  private final Set<Long> pendingLoadChunkKeys = new HashSet<>();
  private final Set<Long> processedChunkKeys = new HashSet<>();
  private final Set<Long> blockedChunkKeys = new HashSet<>();
  private final Set<Long> failedChunkKeys = new HashSet<>();
  private final Map<Long, CompletableFuture<Chunk>> inFlightChunkLoads = new HashMap<>();
  private final Map<Long, Set<RailBlockPos>> pendingRailCandidatesByChunk = new HashMap<>();

  /** 持有 chunk ticket 的区块（chunkKey），用于在 build 完成后释放 */
  private final Set<Long> ticketedChunkKeys = new HashSet<>();

  /** 是否加载 TCC 长连接途经的区块，见 {@link #loadPassThroughChunks}。 */
  private boolean loadPassThroughChunks;

  /** 已发现、还没排进加载的途经区块（chunkKey），按发现先后。 */
  private final Set<Long> pendingPassThroughChunkKeys = new LinkedHashSet<>();

  /** 已当作途经区块处理的区块（chunkKey）：排进了加载、已挂票或加载失败。 */
  private final Set<Long> passThroughChunkKeys = new HashSet<>();

  /** 本次配额内途经区块加载不完时是否已记过日志。 */
  private boolean passThroughShortfallLogged;

  private BlockState[] currentStates;
  private int stateIndex;
  private final Set<RailBlockPos> scannedSignBlocks = new HashSet<>();
  private final Set<Object> scannedTrackedSignKeys = new HashSet<>();

  private Set<String> sectionEnds = Set.of();
  private final Set<RailBlockPos> endRails = new HashSet<>();
  private final Set<RailBlockPos> sectionAnchors = new HashSet<>();

  /** 仅沿确实经过的 RailPiece 读牌。整块扫描还会收进邻线牌子，不能作为定界依据。 */
  void limitToSection(Set<String> ends) {
    sectionEnds = Set.copyOf(ends);
    chunkQueue.clear();
  }

  /** 发现端点就停，不能将端点外侧的分支或邻线纳入重扫。 */
  boolean stopAt(RailBlockPos rail) {
    if (sectionEnds.isEmpty()) {
      return false;
    }
    if (endRails.contains(rail)) {
      return true;
    }
    if (RailBlockAccess.isJunction(access, rail, access.neighbors(rail))) {
      throw new IllegalStateException("区间内部存在道岔分支，请缩小重建范围 " + rail);
    }
    return false;
  }

  void recordSectionAnchor(RailBlockPos rail, String id) {
    if (sectionEnds.isEmpty()) {
      return;
    }
    if (!sectionAnchors.add(rail)) {
      throw new IllegalStateException("同一轨道有多个节点，无法安全定界 " + rail);
    }
    if (sectionEnds.contains(id)) {
      endRails.add(rail);
    }
  }

  private long processedRailSteps;
  private int scannedTileEntities;
  private int scannedSigns;

  public ConnectedRailNodeDiscoverySession(
      World world,
      Set<RailBlockPos> seedRails,
      RailBlockAccess access,
      Consumer<String> debugLogger,
      ChunkLoadOptions chunkLoadOptions,
      Plugin plugin) {
    this.world = Objects.requireNonNull(world, "world");
    this.worldId = world.getUID();
    this.access = Objects.requireNonNull(access, "access");
    this.debugLogger = debugLogger != null ? debugLogger : message -> {};
    this.ticketPlugin = plugin;
    beginChunkLoading(chunkLoadOptions);

    for (RailBlockPos seed : seedRails) {
      if (seed == null) {
        continue;
      }
      if (!access.isRail(seed)) {
        continue;
      }
      if (visitedRails.add(seed)) {
        railQueue.add(seed);
        queueChunk(seed.x() >> 4, seed.z() >> 4);
      }
    }
  }

  /**
   * 启用/刷新“沿轨道扩张时允许加载的区块配额”。
   *
   * <p>用途：build continue 会复用同一个 {@link ConnectedRailNodeDiscoverySession}；每次继续时需要注入新的 chunk
   * 配额与并发上限。
   *
   * <p>注意：当 options.disabled 时，本会话不会尝试加载任何区块，未加载区块会被视为不可达，从而导致探索结果天然“可能缺失”。
   */
  public void beginChunkLoading(ChunkLoadOptions options) {
    this.chunkLoadOptions = options != null ? options : ChunkLoadOptions.disabled();
    this.chunkBudgetRemaining = this.chunkLoadOptions.maxChunks();
    this.passThroughShortfallLogged = false;
    if (!this.chunkLoadOptions.enabled()) {
      return;
    }
    scheduleBlockedChunks();
  }

  /**
   * 是否加载 TCC 长连接中段途经的区块（默认不加载）。
   *
   * <p>长连接上的自动闭塞锚点在区间探索时按位置反查所属轨道段，反查要求区块已加载；只在开启自动闭塞点时需要。 只在启用了 {@link ChunkLoadOptions}
   * 时生效：途经区块与沿轨道扩张共用配额与并发上限，同样挂票、在 {@link #releaseChunkTickets()} 时释放。
   */
  public void loadPassThroughChunks(boolean enabled) {
    this.loadPassThroughChunks = enabled;
  }

  private void scheduleBlockedChunks() {
    if (!chunkLoadOptions.enabled() || chunkBudgetRemaining <= 0 || blockedChunkKeys.isEmpty()) {
      return;
    }
    for (Iterator<Long> iterator = blockedChunkKeys.iterator(); iterator.hasNext(); ) {
      long key = iterator.next();
      if (chunkBudgetRemaining <= 0) {
        return;
      }
      if (!pendingRailCandidatesByChunk.containsKey(key)) {
        iterator.remove();
        continue;
      }
      int chunkX = chunkX(key);
      int chunkZ = chunkZ(key);
      if (world.isChunkLoaded(chunkX, chunkZ)) {
        iterator.remove();
        processLoadedChunk(key, chunkX, chunkZ);
        continue;
      }
      iterator.remove();
      scheduleChunkLoad(key);
    }
  }

  /**
   * 推进一次“沿轨道扩张 + 增量扫描”的探索步骤，直到达到 deadline 或队列耗尽。
   *
   * <p>该方法设计为被主线程每 tick 调用：以时间片推进任务避免一次性卡服（time-sliced execution）。
   *
   * <p>输出写入到 {@code byNodeId} 以去重：当同一 nodeId 被扫描到多次时，会保留“更可信”的记录（例如后续扫描到的牌子覆盖旧记录）。
   *
   * @param deadlineNanos 截止时间（System.nanoTime）
   * @param byNodeId 输出：nodeId → RailNodeRecord（用于聚合/去重）
   * @return 本次 step 推进的工作量计数（用于统计与 status 展示）
   */
  public int step(long deadlineNanos, Map<String, RailNodeRecord> byNodeId) {
    Objects.requireNonNull(byNodeId, "byNodeId");
    int progressed = advance(deadlineNanos, byNodeId);
    // 每次推进后都看一眼：时间片恰好在走完最后一段轨道时用完，也不能漏排途经区块就被判为完成。
    schedulePassThroughChunks();
    return progressed;
  }

  private int advance(long deadlineNanos, Map<String, RailNodeRecord> byNodeId) {
    int progressed = 0;
    // 更激进地限制每 tick 处理量，避免 TrainCarts 轨道查询成为瓶颈
    int maxRailStepsPerTick = 32;
    int maxTileEntitiesPerTick = 128;
    int railStepsThisTick = 0;
    int tileEntitiesThisTick = 0;

    while (System.nanoTime() < deadlineNanos) {
      progressed += stepChunkLoads();

      // 如果有大量异步加载排队，优先等待它们完成，减少主线程压力
      if (inFlightChunkLoads.size() >= chunkLoadOptions.maxConcurrentLoads()) {
        // 有足够多的异步加载正在进行，本 tick 暂停主线程工作
        return progressed;
      }

      if (currentStates != null) {
        // 限制每 tick 处理的 tile entity 数量
        if (tileEntitiesThisTick >= maxTileEntitiesPerTick) {
          return progressed;
        }
        if (stateIndex >= currentStates.length) {
          currentStates = null;
          stateIndex = 0;
          continue;
        }
        BlockState state = currentStates[stateIndex++];
        scannedTileEntities++;
        tileEntitiesThisTick++;
        progressed++;
        if (!(state instanceof Sign sign)) {
          continue;
        }
        RailBlockPos signPos =
            new RailBlockPos(
                sign.getLocation().getBlockX(),
                sign.getLocation().getBlockY(),
                sign.getLocation().getBlockZ());
        if (!scannedSignBlocks.add(signPos)) {
          continue;
        }
        scanTrackedSignsFromSign(sign, byNodeId);
        continue;
      }

      if (!chunkQueue.isEmpty()) {
        Chunk chunk = chunkQueue.poll();
        if (chunk == null) {
          continue;
        }
        currentStates = chunk.getTileEntities();
        stateIndex = 0;
        continue;
      }

      // 限制每 tick 的轨道探索步数，避免 TrainCarts 轨道查询成为瓶颈
      if (railStepsThisTick >= maxRailStepsPerTick) {
        return progressed;
      }

      RailBlockPos current = railQueue.poll();
      if (current == null) {
        return progressed;
      }
      if (!sectionEnds.isEmpty() && !prepareSignColumns(current)) {
        railQueue.addFirst(current);
        return progressed;
      }
      processedRailSteps++;
      progressed++;
      railStepsThisTick++;

      scanSignsFromRailPiece(current, byNodeId);
      if (stopAt(current)) {
        continue;
      }

      if (!chunkLoadOptions.enabled()) {
        Set<RailBlockPos> neighbors = access.neighbors(current);
        for (RailBlockPos neighbor : neighbors) {
          if (neighbor == null) {
            continue;
          }
          if (!access.isRail(neighbor)) {
            continue;
          }
          if (visitedRails.add(neighbor)) {
            railQueue.add(neighbor);
            queueChunk(neighbor.x() >> 4, neighbor.z() >> 4);
          }
        }
        continue;
      }

      Set<RailBlockPos> candidates = access.neighborCandidates(current);
      for (RailBlockPos candidate : candidates) {
        if (candidate == null) {
          continue;
        }
        int chunkX = candidate.x() >> 4;
        int chunkZ = candidate.z() >> 4;
        if (world.isChunkLoaded(chunkX, chunkZ)) {
          queueRailCandidate(candidate);
          continue;
        }
        long key = chunkKey(chunkX, chunkZ);
        pendingRailCandidatesByChunk
            .computeIfAbsent(key, ignored -> new HashSet<>())
            .add(candidate);
        scheduleChunkLoad(key);
      }
      notePassThroughChunks(current);
    }

    return progressed;
  }

  /** 记下这段轨道的路径途经、还没处理过的区块，等沿轨道扩张停下后再排进加载。 */
  private void notePassThroughChunks(RailBlockPos rail) {
    if (!loadPassThroughChunks) {
      return;
    }
    long own = chunkKey(rail.x() >> 4, rail.z() >> 4);
    for (RailBlockPos block : access.pathBlocksInOtherChunks(rail)) {
      if (block == null) {
        continue;
      }
      long key = chunkKey(block.x() >> 4, block.z() >> 4);
      if (key == own
          || passThroughChunkKeys.contains(key)
          || processedChunkKeys.contains(key)
          || queuedChunkKeys.contains(key)) {
        continue;
      }
      pendingPassThroughChunkKeys.add(key);
    }
  }

  /**
   * 沿轨道的扩张全部停下（轨道走完、沿轨道要加载的区块都处理完）后，把途经区块排进加载。
   *
   * <p>排在后面是为了不和沿轨道扩张抢配额：途经区块只用剩下的配额，已加载的直接挂票、不占配额。配额不够的不算 blocked，不让建图暂停：
   * 沿轨道扩张走完时这些区块就不加载了，那几段少切自动闭塞点（建图后的少切汇报会列出）；沿轨道扩张本身因配额暂停时，续跑给了新配额会接着排。同时也是沿轨道要加载的区块（有待处理的轨道候选）交给沿轨道的流程处理。
   */
  private void schedulePassThroughChunks() {
    if (!loadPassThroughChunks
        || !chunkLoadOptions.enabled()
        || pendingPassThroughChunkKeys.isEmpty()
        || !railQueue.isEmpty()
        || !chunkQueue.isEmpty()
        || currentStates != null
        || !chunkLoadQueue.isEmpty()
        || !inFlightChunkLoads.isEmpty()) {
      return;
    }
    for (Iterator<Long> iterator = pendingPassThroughChunkKeys.iterator(); iterator.hasNext(); ) {
      long key = iterator.next();
      if (processedChunkKeys.contains(key)
          || queuedChunkKeys.contains(key)
          || failedChunkKeys.contains(key)
          || pendingRailCandidatesByChunk.containsKey(key)) {
        iterator.remove();
        continue;
      }
      int chunkX = chunkX(key);
      int chunkZ = chunkZ(key);
      if (world.isChunkLoaded(chunkX, chunkZ)) {
        iterator.remove();
        passThroughChunkKeys.add(key);
        // 已加载的也挂票：区间探索之前可能被卸载
        if (ticketPlugin != null && !ticketedChunkKeys.contains(key)) {
          if (world.addPluginChunkTicket(chunkX, chunkZ, ticketPlugin)) {
            ticketedChunkKeys.add(key);
          }
        }
        continue;
      }
      if (chunkBudgetRemaining <= 0) {
        if (!passThroughShortfallLogged) {
          passThroughShortfallLogged = true;
          debugLogger.accept(
              "区块配额用完，TCC 长连接途经区块暂未加载: world="
                  + world.getName()
                  + " chunks="
                  + pendingPassThroughChunkKeys.size());
        }
        return;
      }
      iterator.remove();
      passThroughChunkKeys.add(key);
      chunkBudgetRemaining--;
      pendingLoadChunkKeys.add(key);
      chunkLoadQueue.add(key);
    }
  }

  private int stepChunkLoads() {
    if (!chunkLoadOptions.enabled()) {
      return 0;
    }

    int progressed = 0;
    progressed += completeChunkLoads();
    progressed += startChunkLoads();
    return progressed;
  }

  private int completeChunkLoads() {
    if (inFlightChunkLoads.isEmpty()) {
      return 0;
    }
    int completed = 0;
    for (Iterator<Map.Entry<Long, CompletableFuture<Chunk>>> iterator =
            inFlightChunkLoads.entrySet().iterator();
        iterator.hasNext(); ) {
      Map.Entry<Long, CompletableFuture<Chunk>> entry = iterator.next();
      CompletableFuture<Chunk> future = entry.getValue();
      if (future == null || !future.isDone()) {
        continue;
      }

      long key = entry.getKey();
      iterator.remove();
      pendingLoadChunkKeys.remove(key);

      Chunk chunk;
      try {
        chunk = future.join();
      } catch (Throwable ex) {
        recordFailedLoad(key);
        debugLogger.accept(
            "区块异步加载失败: world="
                + world.getName()
                + " chunk=("
                + chunkX(key)
                + ","
                + chunkZ(key)
                + ")");
        continue;
      }

      if (chunk == null) {
        recordFailedLoad(key);
        continue;
      }

      processLoadedChunk(key, chunkX(key), chunkZ(key));
      completed++;
    }
    return completed;
  }

  /** 记下加载失败。只为途经而加载的区块失败不算沿轨道的失败（不影响建图完整度），只是那段少切闭塞点。 */
  private void recordFailedLoad(long key) {
    Set<RailBlockPos> candidates = pendingRailCandidatesByChunk.remove(key);
    if (candidates == null && passThroughChunkKeys.contains(key)) {
      return;
    }
    failedChunkKeys.add(key);
  }

  private void processLoadedChunk(long key, int chunkX, int chunkZ) {
    Set<RailBlockPos> candidates = pendingRailCandidatesByChunk.remove(key);
    // 只为途经而加载的区块：挂票留到区间探索，不扫牌子，也不算沿轨道触达的区块
    boolean passThroughOnly = candidates == null && passThroughChunkKeys.contains(key);
    if (!passThroughOnly) {
      processedChunkKeys.add(key);
    }
    blockedChunkKeys.remove(key);
    // 添加 chunk ticket 防止区块被卸载
    if (ticketPlugin != null && !ticketedChunkKeys.contains(key)) {
      if (world.addPluginChunkTicket(chunkX, chunkZ, ticketPlugin)) {
        ticketedChunkKeys.add(key);
      }
    }
    if (passThroughOnly) {
      return;
    }
    queueChunk(chunkX, chunkZ);
    if (candidates == null || candidates.isEmpty()) {
      return;
    }
    for (RailBlockPos candidate : candidates) {
      queueRailCandidate(candidate);
    }
  }

  private int startChunkLoads() {
    if (chunkLoadQueue.isEmpty()) {
      return 0;
    }
    if (inFlightChunkLoads.size() >= chunkLoadOptions.maxConcurrentLoads()) {
      return 0;
    }

    int started = 0;
    while (inFlightChunkLoads.size() < chunkLoadOptions.maxConcurrentLoads()) {
      Long key = chunkLoadQueue.poll();
      if (key == null) {
        break;
      }
      pendingLoadChunkKeys.remove(key);
      int chunkX = chunkX(key);
      int chunkZ = chunkZ(key);
      if (world.isChunkLoaded(chunkX, chunkZ)) {
        chunkBudgetRemaining++;
        processLoadedChunk(key, chunkX, chunkZ);
        continue;
      }
      // 使用 BKCommonLib 的异步加载，性能比 Paper 的 getChunkAtAsync 更好
      CompletableFuture<Chunk> future = ChunkUtil.getChunkAsync(world, chunkX, chunkZ);
      inFlightChunkLoads.put(key, future);
      started++;
    }
    return started;
  }

  private void scheduleChunkLoad(long key) {
    if (!chunkLoadOptions.enabled()) {
      return;
    }
    if (processedChunkKeys.contains(key) || failedChunkKeys.contains(key)) {
      return;
    }
    if (pendingLoadChunkKeys.contains(key) || inFlightChunkLoads.containsKey(key)) {
      return;
    }
    if (chunkBudgetRemaining <= 0) {
      blockedChunkKeys.add(key);
      return;
    }
    chunkBudgetRemaining--;
    pendingLoadChunkKeys.add(key);
    chunkLoadQueue.add(key);
  }

  private void queueRailCandidate(RailBlockPos candidate) {
    if (candidate == null) {
      return;
    }
    if (!world.isChunkLoaded(candidate.x() >> 4, candidate.z() >> 4)) {
      return;
    }
    RailPiece piece =
        RailPiece.create(world.getBlockAt(candidate.x(), candidate.y(), candidate.z()));
    if (piece == null || piece.isNone()) {
      return;
    }
    Block railBlock = piece.block();
    RailBlockPos anchor = new RailBlockPos(railBlock.getX(), railBlock.getY(), railBlock.getZ());
    if (visitedRails.add(anchor)) {
      railQueue.add(anchor);
      queueChunk(anchor.x() >> 4, anchor.z() >> 4);
    }
  }

  private void queueChunk(int chunkX, int chunkZ) {
    if (!world.isChunkLoaded(chunkX, chunkZ)) {
      return;
    }
    long key = (((long) chunkX) << 32) ^ (chunkZ & 0xffffffffL);
    if (!queuedChunkKeys.add(key)) {
      return;
    }
    // 为已加载的区块添加 ticket，防止在 discovery 和 edge 阶段之间被卸载
    if (ticketPlugin != null && !ticketedChunkKeys.contains(key)) {
      if (world.addPluginChunkTicket(chunkX, chunkZ, ticketPlugin)) {
        ticketedChunkKeys.add(key);
      }
    }
    if (sectionEnds.isEmpty()) {
      chunkQueue.add(world.getChunkAt(chunkX, chunkZ));
    }
  }

  /**
   * @return 是否完全完成：所有可达轨道已处理完毕，且没有“待加载的 blocked chunk”。
   */
  public boolean isDone() {
    return isIdle() && blockedChunkKeys.isEmpty();
  }

  /**
   * @return 是否暂停：队列已空但仍有 blocked chunk 等待配额加载（可用 /fta graph continue 续跑）。
   */
  public boolean isPaused() {
    return isIdle() && !blockedChunkKeys.isEmpty();
  }

  /**
   * 释放所有持有的 chunk tickets。
   *
   * <p>在 build 完成或取消后调用，允许之前为了探索而加载的区块被正常卸载。
   */
  public void releaseChunkTickets() {
    if (ticketPlugin == null || ticketedChunkKeys.isEmpty()) {
      return;
    }
    for (long key : ticketedChunkKeys) {
      int chunkX = chunkX(key);
      int chunkZ = chunkZ(key);
      world.removePluginChunkTicket(chunkX, chunkZ, ticketPlugin);
    }
    debugLogger.accept("释放 chunk tickets: " + ticketedChunkKeys.size() + " 个");
    ticketedChunkKeys.clear();
  }

  /**
   * @return 当前持有的 chunk ticket 数量。
   */
  public int ticketedChunks() {
    return ticketedChunkKeys.size();
  }

  private boolean isIdle() {
    return railQueue.isEmpty()
        && chunkQueue.isEmpty()
        && currentStates == null
        && chunkLoadQueue.isEmpty()
        && inFlightChunkLoads.isEmpty();
  }

  public Set<RailBlockPos> visitedRails() {
    return Set.copyOf(visitedRails);
  }

  public int visitedRailBlocks() {
    return visitedRails.size();
  }

  public int queueSize() {
    return railQueue.size();
  }

  public long processedRailSteps() {
    return processedRailSteps;
  }

  public int scannedTileEntities() {
    return scannedTileEntities;
  }

  public int scannedSigns() {
    return scannedSigns;
  }

  public int scannedChunks() {
    return queuedChunkKeys.size();
  }

  /**
   * @return 仍待加载的 chunk 数量（blocked）。
   */
  public int pendingChunksToLoad() {
    return blockedChunkKeys.size();
  }

  public int inFlightChunks() {
    return inFlightChunkLoads.size();
  }

  public int failedChunks() {
    return failedChunkKeys.size();
  }

  /** 返回本次会话扫描到的重复 nodeId 列表（仅诊断用途）。 */
  public java.util.List<DuplicateNodeId> duplicateNodeIds() {
    return duplicateCollector.duplicates();
  }

  private static long chunkKey(int chunkX, int chunkZ) {
    return (((long) chunkX) << 32) ^ (chunkZ & 0xffffffffL);
  }

  private static int chunkX(long key) {
    return (int) (key >> 32);
  }

  private static int chunkZ(long key) {
    return (int) key;
  }

  /** 现场重查需要读轨道周围一格内的牌柱，先用发现阶段的预算异步加载，不能让 TC 在主线程补加载。 */
  boolean prepareSignColumns(RailBlockPos pos) {
    boolean ready = true;
    for (int x = (pos.x() - 1) >> 4; x <= ((pos.x() + 1) >> 4); x++) {
      for (int z = (pos.z() - 1) >> 4; z <= ((pos.z() + 1) >> 4); z++) {
        if (world.isChunkLoaded(x, z)) {
          queueChunk(x, z);
          continue;
        }
        long key = chunkKey(x, z);
        scheduleChunkLoad(key);
        if (!pendingLoadChunkKeys.contains(key) && !inFlightChunkLoads.containsKey(key)) {
          throw new IllegalStateException("区间牌子周围区块未能加载，请核对配额和区块 " + x + "," + z);
        }
        ready = false;
      }
    }
    return ready;
  }

  private void scanSignsFromRailPiece(RailBlockPos railPos, Map<String, RailNodeRecord> byNodeId) {
    if (railPos == null) {
      return;
    }
    if (!world.isChunkLoaded(railPos.x() >> 4, railPos.z() >> 4)) {
      return;
    }

    RailPiece piece = RailPiece.create(world.getBlockAt(railPos.x(), railPos.y(), railPos.z()));
    if (piece == null || piece.isNone()) {
      if (!sectionEnds.isEmpty()) {
        throw new IllegalStateException("区间轨道已变化 " + railPos);
      }
      return;
    }

    TrackedSign[] signs =
        sectionEnds.isEmpty() ? piece.signs() : RailLookup.discoverSignsAtRailPiece(piece);
    if (!sectionEnds.isEmpty() && signs == null) {
      throw new IllegalStateException("无法读取区间轨道牌子 " + railPos);
    }
    if (signs == null || signs.length == 0) {
      return;
    }

    for (TrackedSign tracked : signs) {
      if (tracked == null) {
        continue;
      }

      // 使用 TC 的关联与唯一键，避免重复扫描同一轨道牌面。
      Object uniqueKey = tracked.getUniqueKey();
      if (uniqueKey != null && !scannedTrackedSignKeys.add(uniqueKey)) {
        continue;
      }
      scannedSigns++;
      (sectionEnds.isEmpty()
              ? GraphSignParsers.parse(tracked)
              : GraphSignParsers.parseSection(tracked, world.getName(), railPos))
          .ifPresent(
              def -> {
                recordSectionAnchor(railPos, def.nodeId().value());
                RailBlockPos anchorPos = resolveRailPosFromTrackedSign(tracked, railPos);
                int x = anchorPos.x();
                int y = anchorPos.y();
                int z = anchorPos.z();
                {
                  Optional<RailBlockPos> parsed = GraphSignParsers.railPosOf(def);
                  if (parsed.isPresent()) {
                    RailBlockPos pos = parsed.get();
                    x = pos.x();
                    y = pos.y();
                    z = pos.z();
                  }
                }
                RailNodeRecord record =
                    new RailNodeRecord(
                        worldId,
                        def.nodeId(),
                        def.nodeType(),
                        x,
                        y,
                        z,
                        def.trainCartsDestination(),
                        def.waypointMetadata(),
                        def.doorDirection());
                duplicateCollector.record(
                    def.nodeId(),
                    new DuplicateNodeId.Occurrence(
                        def.nodeType(), x, y, z, /* virtualSign= */ !tracked.isRealSign()));
                RailNodeRecord existing = byNodeId.put(def.nodeId().value(), record);
                if (existing != null && !existing.equals(record)) {
                  debugLogger.accept(
                      "扫描到重复 nodeId，已用 railPiece.signs() 结果覆盖: node="
                          + def.nodeId().value()
                          + " @ "
                          + world.getName()
                          + " ("
                          + x
                          + ","
                          + y
                          + ","
                          + z
                          + "), existing=("
                          + existing.x()
                          + ","
                          + existing.y()
                          + ","
                          + existing.z()
                          + ")");
                }
              });
    }
  }

  private void scanTrackedSignsFromSign(Sign sign, Map<String, RailNodeRecord> byNodeId) {
    if (sign == null) {
      return;
    }
    RailPiece piece = RailLookup.discoverRailPieceFromSign(sign.getBlock());
    if (piece == null || piece.isNone()) {
      return;
    }
    TrackedSign[] signs = RailLookup.discoverSignsAtRailPiece(piece);
    if (signs == null || signs.length == 0) {
      return;
    }
    for (TrackedSign tracked : signs) {
      if (tracked == null) {
        continue;
      }
      Object uniqueKey = tracked.getUniqueKey();
      if (uniqueKey != null && !scannedTrackedSignKeys.add(uniqueKey)) {
        continue;
      }
      scannedSigns++;
      GraphSignParsers.parse(tracked)
          .ifPresent(
              def -> {
                RailBlockPos anchorPos =
                    resolveRailPosFromTrackedSign(
                        tracked,
                        new RailBlockPos(
                            sign.getLocation().getBlockX(),
                            sign.getLocation().getBlockY(),
                            sign.getLocation().getBlockZ()));
                int x = anchorPos.x();
                int y = anchorPos.y();
                int z = anchorPos.z();
                {
                  Optional<RailBlockPos> parsed = GraphSignParsers.railPosOf(def);
                  if (parsed.isPresent()) {
                    RailBlockPos pos = parsed.get();
                    x = pos.x();
                    y = pos.y();
                    z = pos.z();
                  }
                }
                RailNodeRecord record =
                    new RailNodeRecord(
                        worldId,
                        def.nodeId(),
                        def.nodeType(),
                        x,
                        y,
                        z,
                        def.trainCartsDestination(),
                        def.waypointMetadata(),
                        def.doorDirection());
                duplicateCollector.record(
                    def.nodeId(),
                    new DuplicateNodeId.Occurrence(
                        def.nodeType(), x, y, z, /* virtualSign= */ !tracked.isRealSign()));
                RailNodeRecord existing = byNodeId.put(def.nodeId().value(), record);
                if (existing != null && !existing.equals(record)) {
                  debugLogger.accept(
                      "扫描到重复 nodeId，已用 railPiece.signs() 结果覆盖: node="
                          + def.nodeId().value()
                          + " @ "
                          + world.getName()
                          + " ("
                          + x
                          + ","
                          + y
                          + ","
                          + z
                          + "), existing=("
                          + existing.x()
                          + ","
                          + existing.y()
                          + ","
                          + existing.z()
                          + ")");
                }
              });
    }
  }

  /**
   * 解析节点牌子对应的“锚点轨道坐标”。
   *
   * <p>真实牌子优先使用牌子方块坐标；虚拟牌子（TCC TrackNodeSign）回退为轨道方块坐标。
   */
  private RailBlockPos resolveRailPosFromTrackedSign(TrackedSign tracked, RailBlockPos fallback) {
    if (tracked == null) {
      return fallback;
    }
    if (tracked.isRealSign()) {
      Block signBlock = tracked.signBlock;
      if (signBlock != null) {
        return new RailBlockPos(signBlock.getX(), signBlock.getY(), signBlock.getZ());
      }
    }
    RailPiece rail = tracked.getRail();
    if (rail == null || rail.block() == null) {
      return fallback;
    }
    Block block = rail.block();
    return new RailBlockPos(block.getX(), block.getY(), block.getZ());
  }
}
