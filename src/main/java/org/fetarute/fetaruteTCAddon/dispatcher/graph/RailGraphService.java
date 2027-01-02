package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import org.bukkit.World;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockSpans;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphSignature;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.control.EdgeOverrideRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry.RailTrackGeometry;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry.TrackGeometryStatus;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingEdgeSignature;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.network.RailNetworkCache;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailComponentCautionRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeOverrideRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailGraphSnapshotRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailInterlockingSnapshotRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailComponentCautionRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailEdgeOverrideRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailEdgeRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailGraphSnapshotRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailInterlockingSnapshotRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailNodeRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.TrainPositionResolver;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/** 管理各世界的 RailGraph 快照，供命令与运行时调度复用。 */
public final class RailGraphService {

  private final Consumer<String> debugLogger;
  private final UUID trackSourceSessionId = UUID.randomUUID();
  private final Object trackSourceLock = new Object();
  private final Map<UUID, TrackSourceState> trackSources = new HashMap<>();

  /** 来源状态独立于快照生命周期；移除或重载快照不能使旧构建凭据重新有效。 */
  private static final class TrackSourceState {
    private long epoch;
    private final Set<Object> activeEdits = Collections.newSetFromMap(new IdentityHashMap<>());
  }

  /** 图提交至发布或撤销之间，读库不能把尚未生效的快照当作恢复依据。运行时照常读旧内存图。 */
  private final ConcurrentMap<UUID, CompletableFuture<Void>> graphWrites =
      new ConcurrentHashMap<>();

  /** 由主线程登记一次图写入。正常收尾在主线程完成信号，插件停用回不来时取消信号。 */
  public void beginGraphWrite(UUID worldId, CompletableFuture<Void> done) {
    if (graphWrites.putIfAbsent(worldId, done) != null) {
      throw new IllegalStateException("本世界仍在提交调度图");
    }
    done.whenComplete((ignored, failure) -> graphWrites.remove(worldId, done));
  }

  /** 牌子同步用。信号只用于登记后续回调，调用线程不能等待它。 */
  public boolean deferUntilGraphWriteDone(UUID worldId, Runnable action) {
    var done = graphWrites.get(worldId);
    if (done == null || done.isDone()) {
      return false;
    }
    done.thenRun(action);
    return true;
  }

  private boolean graphWriteInProgress(UUID worldId) {
    var done = graphWrites.get(worldId);
    return done != null && !done.isDone();
  }

  private final ConcurrentMap<UUID, RailGraphSnapshot> snapshots = new ConcurrentHashMap<>();
  private final ConcurrentMap<UUID, RailInterlockingState> lastActivatedInterlockingStates =
      new ConcurrentHashMap<>();
  private final ConcurrentMap<UUID, RailGraphStaleState> staleStates = new ConcurrentHashMap<>();
  private final ConcurrentMap<UUID, RailGraphComponentIndex> componentIndexes =
      new ConcurrentHashMap<>();
  private final ConcurrentMap<UUID, ConcurrentMap<EdgeId, RailEdgeOverrideRecord>> edgeOverrides =
      new ConcurrentHashMap<>();

  /**
   * {@link #edgeOverrides(UUID)} 的只读快照：运行时每次解析调度图都要取一次，覆盖却只在运维命令与加载时变。
   *
   * <p>改覆盖与建快照都在 {@link #edgeOverrideLock} 里做，建好的快照不会漏掉一次修改；读已有快照不加锁。
   */
  private final ConcurrentMap<UUID, Map<EdgeId, RailEdgeOverrideRecord>> edgeOverrideSnapshots =
      new ConcurrentHashMap<>();

  /**
   * 生效图里自动闭塞点串成的有名区间：有名区间 ID → 依次经过的子区间。
   *
   * <p>运维覆盖写在有名区间上（A–B），{@link #edgeOverrides(UUID)} 按它把同一条覆盖套到每个子区间；随图激活更新，与覆盖快照同锁。
   */
  private final ConcurrentMap<UUID, Map<EdgeId, List<EdgeId>>> autoBlockSubEdges =
      new ConcurrentHashMap<>();

  /**
   * 待重建的位置：TCC 改轨与有交路在用的节点牌子变化处（见 {@link PendingRebuildCell}）。
   *
   * <p>生效图里足迹含这些方块的区间（连同整段有名区间）在 {@link #edgeOverrides(UUID)} 里按封锁处理；激活新图后由 {@link #applyReleases}
   * 去掉事务已解封的方块。封锁随牌子和轨道编辑写入，载入图时一并读回。与覆盖快照同锁。
   */
  private final ConcurrentMap<UUID, Set<PendingRebuildCell>> pendingRebuild =
      new ConcurrentHashMap<>();

  /** 按图实例缓存缺失足迹区间的搜索范围，完整图的空位置查询无需遍历所有边。 */
  private final ConcurrentMap<UUID, UnindexedEdges> unindexedEdgeCache = new ConcurrentHashMap<>();

  private final Object edgeOverrideLock = new Object();
  private volatile boolean verifyTrackGeometry;
  private final ConcurrentMap<UUID, ConcurrentMap<EdgeId, TrackGeometryIssue>> trackGeometryIssues =
      new ConcurrentHashMap<>();

  /** 几何核验状态与本轮首次记录时间；WAITING 表示仍在核验。 */
  public record TrackGeometryIssue(
      TrackGeometryStatus status, Instant since, Optional<RailFootprintCell> sample) {
    public TrackGeometryIssue {
      Objects.requireNonNull(status, "status");
      Objects.requireNonNull(since, "since");
      Objects.requireNonNull(sample, "sample");
    }

    public TrackGeometryIssue(TrackGeometryStatus status, Instant since) {
      this(status, since, Optional.empty());
    }
  }

  /** 启用几何认证；必须在启动预热之前调用，保证旧图首次可见时已带封锁。 */
  public void requireTrackGeometryVerification() {
    verifyTrackGeometry = true;
  }

  /** 现场重建仅等待尚未出结果的区间。核验失败保留封锁，不让它永久阻塞其他区间的恢复。 */
  public boolean hasPendingTrackGeometry(UUID worldId) {
    var issues = worldId == null ? null : trackGeometryIssues.get(worldId);
    if (issues != null) {
      for (var issue : issues.values()) {
        if (issue.status() == TrackGeometryStatus.WAITING) {
          return true;
        }
      }
    }
    return false;
  }

  /** 核验状态快照：查询不读现场轨道，不改变授权。 */
  public Map<EdgeId, TrackGeometryIssue> trackGeometryIssues(UUID worldId) {
    var issues = trackGeometryIssues.get(worldId);
    return issues == null ? Map.of() : Map.copyOf(issues);
  }

  /** 只有当前图的核验结果才能修改封锁；成功仅撤掉几何封锁，不影响手动或待重建封锁。 */
  public void finishTrackGeometryCheck(
      UUID worldId, RailGraph graph, EdgeId edge, TrackGeometryStatus failure) {
    finishTrackGeometryCheck(worldId, graph, edge, failure, Optional.empty());
  }

  /** 附带未通过核验的实际采样位置，供待重建诊断定位。 */
  public void finishTrackGeometryCheck(
      UUID worldId,
      RailGraph graph,
      EdgeId edge,
      TrackGeometryStatus failure,
      Optional<RailFootprintCell> sample) {
    synchronized (edgeOverrideLock) {
      RailGraphSnapshot snapshot = snapshots.get(worldId);
      if (snapshot == null || snapshot.graph() != graph) {
        return;
      }
      var updated = trackGeometryIssues.get(worldId);
      if (updated == null) {
        return;
      }
      TrackGeometryIssue previous = updated.get(edge);
      if (previous == null || previous.status() != TrackGeometryStatus.WAITING) {
        return;
      }
      if (failure == TrackGeometryStatus.VERIFIED) {
        updated.remove(edge);
      } else {
        updated.put(edge, new TrackGeometryIssue(failure, previous.since(), sample));
      }
      edgeOverrideSnapshots.remove(worldId);
      snapshotVersion.incrementAndGet();
    }
  }

  /** 快照每次增删递增，跨世界路网据此判断要不要重建。 */
  private final java.util.concurrent.atomic.AtomicLong snapshotVersion =
      new java.util.concurrent.atomic.AtomicLong();

  private volatile boolean crossWorld;
  private volatile org.fetarute.fetaruteTCAddon.dispatcher.graph.portal.PortalLinkRegistry
      portalLinks;

  /** 跨世界路网：输入变了或定时封锁到期才重建，能用旧网时放到后台建（见 {@link RailNetworkCache}）。 */
  private final RailNetworkCache networkCache;

  /** 运行时图可能变了（换图、移出、覆盖增删、路网换新）之后的回调，见 {@link #addRuntimeGraphListener}。 */
  private final List<Runnable> runtimeGraphListeners = new CopyOnWriteArrayList<>();

  private final ConcurrentMap<UUID, ConcurrentMap<String, RailComponentCautionRecord>>
      componentCautions = new ConcurrentHashMap<>();
  private volatile SnapshotActivationGuard snapshotActivationGuard = scope -> Optional.empty();
  private volatile Executor backgroundExecutor;

  public RailGraphService() {
    this(message -> {});
  }

  public RailGraphService(Consumer<String> debugLogger) {
    this.debugLogger = debugLogger != null ? debugLogger : message -> {};
    this.networkCache = new RailNetworkCache(this::fireRuntimeGraphChanged, this.debugLogger);
  }

  /**
   * 注册运行时图变化的回调：快照激活或移出、边覆盖增删、跨世界路网换新之后各调一次。
   *
   * <p>回调可能在任意线程上被调用（路网后台重建在后台线程换新），必须线程安全、不阻塞；只适合登记一个“稍后处理”的请求。 回调抛的异常只记日志。
   */
  public void addRuntimeGraphListener(Runnable listener) {
    if (listener != null) {
      runtimeGraphListeners.add(listener);
    }
  }

  /** 移除运行时图变化的回调。 */
  public void removeRuntimeGraphListener(Runnable listener) {
    runtimeGraphListeners.remove(listener);
  }

  /**
   * 后台执行器：跨世界路网后台重建、快照激活后的索引与路网预热、运行时从库重载时组装图都交给它；{@code null}（默认）时路网一律在调用方线程上
   * 同步重建，激活后不预热（第一次查询时懒加载），从库重载同步做。
   *
   * <p>建图命令在切换前已用 {@link #prepareSnapshot} 建好；启动加载与各命令的同步兜底切换前没有准备，激活后由这里预热，主线程的第一次占用/授权查询
   * 多半直接命中。索引预热到一半时主线程来查，会等它建完，不比自己建更久。
   *
   * <p>插件停用时先置空再关执行器。跨世界关闭时不建路网，与此无关。
   */
  public void setBackgroundExecutor(Executor executor) {
    this.backgroundExecutor = executor;
    networkCache.setExecutor(executor);
  }

  /** 判断路网里定时封锁是否到期用的时钟（测试注入）。 */
  void setNetworkClock(Clock clock) {
    networkCache.setClock(clock);
  }

  private void fireRuntimeGraphChanged() {
    for (Runnable listener : runtimeGraphListeners) {
      try {
        listener.run();
      } catch (RuntimeException ex) {
        debugLogger.accept("运行时图变化回调失败: " + ex);
      }
    }
  }

  /** 记录指定世界的轨道来源变化，即使该世界还没有图快照也必须计数。 */
  public long recordTrackSourceChange(UUID worldId) {
    Objects.requireNonNull(worldId, "worldId");
    synchronized (trackSourceLock) {
      TrainPositionResolver.invalidateTrackDistances(worldId);
      return ++trackSources.computeIfAbsent(worldId, ignored -> new TrackSourceState()).epoch;
    }
  }

  /** 返回指定世界的来源版本，与图快照的全局版本相互独立。 */
  public long trackSourceEpoch(UUID worldId) {
    Objects.requireNonNull(worldId, "worldId");
    synchronized (trackSourceLock) {
      TrackSourceState state = trackSources.get(worldId);
      return state == null ? 0L : state.epoch;
    }
  }

  /** 以对象身份登记尚未结束的编辑；同一 token 重复 Before 不叠加引用计数。 */
  public void beginTrackSourceEdit(UUID worldId, Object token) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(token, "token");
    synchronized (trackSourceLock) {
      TrackSourceState state =
          trackSources.computeIfAbsent(worldId, ignored -> new TrackSourceState());
      if (state.activeEdits.add(token)) {
        TrainPositionResolver.invalidateTrackDistances(worldId);
        state.epoch++;
      }
    }
  }

  /**
   * 仅结束相同身份 token 的编辑；其他节点或等值对象不能解除编辑保护。
   *
   * <p>即使没有匹配的 Before，也推进版本：After 或退出编辑清理可能已经改变来源，不能让之前捕获的构建继续提交。
   */
  public void endTrackSourceEdit(UUID worldId, Object token) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(token, "token");
    synchronized (trackSourceLock) {
      TrackSourceState state =
          trackSources.computeIfAbsent(worldId, ignored -> new TrackSourceState());
      state.activeEdits.remove(token);
      TrainPositionResolver.invalidateTrackDistances(worldId);
      state.epoch++;
    }
  }

  /** 在探索开始前取得来源凭据；尚有活动编辑时应拒绝捕获。 */
  public TrackSourceStamp captureTrackSource(UUID worldId) {
    Objects.requireNonNull(worldId, "worldId");
    synchronized (trackSourceLock) {
      TrackSourceState state = trackSources.get(worldId);
      if (state != null && !state.activeEdits.isEmpty()) {
        throw new TrackSourceChangedException("轨道仍在编辑，请结束编辑后重新构建");
      }
      return new TrackSourceStamp(trackSourceSessionId, state == null ? 0L : state.epoch);
    }
  }

  /** 在续跑、候选激活和写库前核验来源会话、版本与活动编辑状态。 */
  public void validateTrackSource(UUID worldId, TrackSourceStamp source) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(source, "source");
    synchronized (trackSourceLock) {
      TrackSourceState state = trackSources.get(worldId);
      if (!trackSourceSessionId.equals(source.sessionId())
          || source.epoch() != (state == null ? 0L : state.epoch)
          || (state != null && !state.activeEdits.isEmpty())) {
        throw new TrackSourceChangedException("轨道来源已变化或仍在编辑，请从头重新构建");
      }
    }
  }

  /** 来源已变化或仍在编辑，当前构建必须丢弃并从头重新探索。 */
  public static final class TrackSourceChangedException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    public TrackSourceChangedException(String message) {
      super(message);
    }
  }

  /** 图快照版本：任何世界的快照切换、移出都会让它变；按它判断按旧图算的缓存是否作废。 */
  public long snapshotVersion() {
    return snapshotVersion.get();
  }

  public void putSnapshot(World world, RailGraph graph, Instant builtAt) {
    putSnapshot(world, graph, builtAt, Set.of());
  }

  /**
   * 同 {@link #putSnapshot(World, RailGraph, Instant)}，并说明哪些区间的几何凭据是本次构建刚从现场采集的。
   *
   * @param captured 本次探索走过、凭据在探索期间采集且来源校验通过的区间：换上后不必再等几何核验
   */
  public void putSnapshot(World world, RailGraph graph, Instant builtAt, Set<EdgeId> captured) {
    Objects.requireNonNull(world, "world");
    Objects.requireNonNull(graph, "graph");
    Objects.requireNonNull(builtAt, "builtAt");
    Objects.requireNonNull(captured, "captured");
    activateSnapshot(world.getUID(), graph, builtAt, true, null, captured);
  }

  /** 换图前问：有没有列车还占着这次切换涉及的资源。 */
  @FunctionalInterface
  public interface SnapshotActivationGuard {
    /**
     * @param scope 这次切换涉及的节点和区间
     * @return 挡住这次切换的列车；没有时为空
     */
    Optional<String> blockingTrain(GraphSwitchScope scope);
  }

  /**
   * 设置图快照激活前的静默条件检查。
   *
   * <p>只有 old/new 物理联锁资源投影发生变化时才调用该 guard。运行时应注入“当前没有任何占用 claim”；默认恒为 true，以保持独立图测试与启动预热兼容。
   */
  public void setSnapshotActivationGuard(SnapshotActivationGuard snapshotActivationGuard) {
    this.snapshotActivationGuard =
        Objects.requireNonNull(snapshotActivationGuard, "snapshotActivationGuard");
  }

  /**
   * 在持久化新快照前校验其物理联锁资源投影是否允许切换。
   *
   * <p>建图和局部维护在后台写库前与回到主线程后分别复核， 期间有新占用则保留内存图并按原差异撤回写入。
   *
   * @throws IllegalStateException 资源投影变化且当前仍有占用 claim
   */
  public void validateSnapshotActivation(World world, RailGraph graph) {
    Objects.requireNonNull(world, "world");
    Objects.requireNonNull(graph, "graph");
    validateSnapshotActivation(world.getUID(), graph, null);
  }

  /** 复用后台核对的投影差异和检查范围，阻挡列车仍按此刻的占用和排队判断。 */
  public void validatePreparedActivation(World world, PreparedSnapshot prepared) {
    validateSnapshotActivation(world.getUID(), prepared.graph(), prepared);
  }

  /**
   * 激活一张在旧图上只增不改的增补图，跳过"仍有任何占用就拒绝切换联锁投影"的全局闸。
   *
   * <p>调用方必须已经逐键核验：受影响的旧区间（资源键会变的那些）当前没有任何占用与排队。全局闸只看"有没有占用"，运行中几乎总是有，
   * 增补便永远做不了；逐键核验覆盖的正是它要防的事——旧键被持有时换图，新旧申请会互相看不见。
   */
  public void putVerifiedAppendSnapshot(World world, RailGraph graph, Instant builtAt) {
    putVerifiedAppendSnapshot(world, graph, builtAt, Set.of());
  }

  /**
   * 同 {@link #putVerifiedAppendSnapshot(World, RailGraph, Instant)}；{@code captured} 见 {@link
   * #putSnapshot(World, RailGraph, Instant, Set)}。
   */
  public void putVerifiedAppendSnapshot(
      World world, RailGraph graph, Instant builtAt, Set<EdgeId> captured) {
    Objects.requireNonNull(world, "world");
    Objects.requireNonNull(graph, "graph");
    Objects.requireNonNull(builtAt, "builtAt");
    Objects.requireNonNull(captured, "captured");
    activateSnapshot(world.getUID(), graph, builtAt, false, null, captured);
  }

  /** 同 {@link #putSnapshot(World, RailGraph, Instant)}，切换的是切换前已准备好的图。 */
  public void putSnapshot(World world, PreparedSnapshot prepared, Instant builtAt) {
    putSnapshot(world, prepared, builtAt, Set.of());
  }

  /** 同 {@link #putSnapshot(World, RailGraph, Instant, Set)}，切换的是切换前已准备好的图。 */
  public void putSnapshot(
      World world, PreparedSnapshot prepared, Instant builtAt, Set<EdgeId> captured) {
    Objects.requireNonNull(world, "world");
    Objects.requireNonNull(prepared, "prepared");
    Objects.requireNonNull(builtAt, "builtAt");
    Objects.requireNonNull(captured, "captured");
    activateSnapshot(world.getUID(), prepared.graph(), builtAt, true, prepared, captured);
  }

  /** 同 {@link #putVerifiedAppendSnapshot(World, RailGraph, Instant)}，切换的是切换前已准备好的图。 */
  public void putVerifiedAppendSnapshot(World world, PreparedSnapshot prepared, Instant builtAt) {
    putVerifiedAppendSnapshot(world, prepared, builtAt, Set.of());
  }

  /** 同 {@link #putVerifiedAppendSnapshot(World, RailGraph, Instant, Set)}，切换的是切换前已准备好的图。 */
  public void putVerifiedAppendSnapshot(
      World world, PreparedSnapshot prepared, Instant builtAt, Set<EdgeId> captured) {
    Objects.requireNonNull(world, "world");
    Objects.requireNonNull(prepared, "prepared");
    Objects.requireNonNull(builtAt, "builtAt");
    Objects.requireNonNull(captured, "captured");
    activateSnapshot(world.getUID(), prepared.graph(), builtAt, false, prepared, captured);
  }

  /**
   * 切换前为新图建好派生数据，可在任意线程调用（只读不可变的图与线程安全的快照表、覆盖表、传送门登记）。
   *
   * <p>建好连通分量、冲突走廊与单线 section 三份索引；跨世界开启且有传送门连接时，再按此刻各世界的快照（本世界换成新图）与运维覆盖 拼一张路网候选（{@link
   * RailNetworkCache#prebuild}）。切换时只要期间各世界快照、运维覆盖与传送门连接都没变，候选就交给路网缓存换上；变过则丢弃，
   * 路网照旧由缓存按需重建。建索引出错不抛出，留给第一次查询懒加载。
   *
   * @param worldId 新图所属世界
   * @param graph 将要切换上去的图
   */
  public PreparedSnapshot prepareSnapshot(UUID worldId, RailGraph graph) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(graph, "graph");
    if (graph instanceof SimpleRailGraph simple && !simple.prewarmIndexes()) {
      debugLogger.accept("调度图索引预建失败，第一次查询时再建: world=" + worldId);
    }
    var projection =
        Optional.ofNullable(snapshots.get(worldId))
            .map(
                previous -> {
                  var state = interlockingState(previous.graph());
                  var scope =
                      state.sameResourceProjection(interlockingState(graph))
                          ? Optional.<GraphSwitchScope>empty()
                          : Optional.of(switchScope(previous, state, graph));
                  return new PreparedProjection(previous, state, scope);
                });
    org.fetarute.fetaruteTCAddon.dispatcher.graph.portal.PortalLinkRegistry links = portalLinks;
    if (!crossWorld || links == null) {
      return new PreparedSnapshot(graph, projection, null, null, Map.of());
    }
    // 先记版本与连接修订号，再读快照与连接：期间有任何变化，切换时版本或修订号就对不上。
    long version = snapshotVersion.get();
    long revision = links.revision();
    RailNetworkCache.Inputs inputs = networkInputs(version, revision, links, worldId, graph);
    if (inputs.links().isEmpty()) {
      return new PreparedSnapshot(graph, projection, null, null, Map.of());
    }
    return new PreparedSnapshot(
        graph,
        projection,
        networkCache.prebuild(inputs),
        links,
        inputs.overrides().getOrDefault(worldId, Map.of()));
  }

  /**
   * 换上新图。几何认证开启时，只有凭据未经认证的区间进入核验并保持封锁：本次刚采集的（{@code captured}）与旧图里已核验通过、凭据原样保留的区间不再等待。
   * 没有旧图（启动、首次构建）时全部核验。
   */
  private void activateSnapshot(
      UUID worldId,
      RailGraph graph,
      Instant builtAt,
      boolean enforceProjectionGuard,
      PreparedSnapshot prepared,
      Set<EdgeId> captured) {
    if (enforceProjectionGuard) {
      validateSnapshotActivation(worldId, graph, prepared);
    }
    RailInterlockingState nextState = interlockingState(graph);
    RailGraphComponentIndex nextComponentIndex = componentIndexOf(graph);
    long previousVersion = snapshotVersion.get();
    var subEdges =
        prepared != null && prepared.graph() == graph ? prepared.subEdges : subEdgesOf(graph);
    synchronized (edgeOverrideLock) {
      autoBlockSubEdges.put(worldId, subEdges);
      if (verifyTrackGeometry) {
        trackGeometryIssues.put(worldId, nextGeometryIssues(worldId, graph, captured));
      }
      edgeOverrideSnapshots.remove(worldId);
    }
    snapshots.put(worldId, new RailGraphSnapshot(graph, builtAt));
    TrainPositionResolver.invalidateTrackDistances(worldId);
    unindexedEdgeCache.remove(worldId);
    long version = snapshotVersion.incrementAndGet();
    componentIndexes.put(worldId, nextComponentIndex);
    lastActivatedInterlockingStates.put(worldId, nextState);
    staleStates.remove(worldId);
    traceInterlockingCoverage(worldId, nextState);
    installPreparedNetwork(worldId, prepared, graph, previousVersion, version);
    fireRuntimeGraphChanged();
    schedulePrewarm(worldId, graph);
  }

  /** 预览和换图按同一标准判断哪些凭据仍需认证，避免用未认证的曲线代替已开放区间。 */
  private ConcurrentMap<EdgeId, TrackGeometryIssue> nextGeometryIssues(
      UUID worldId, RailGraph graph, Set<EdgeId> captured) {
    // 旧图换上时还没开认证（没有核验表）就不能信它：没核过不等于核过了
    RailGraphSnapshot previous =
        trackGeometryIssues.containsKey(worldId) ? snapshots.get(worldId) : null;
    Map<EdgeId, TrackGeometryIssue> previousIssues = trackGeometryIssues(worldId);
    ConcurrentMap<EdgeId, TrackGeometryIssue> issues = new ConcurrentHashMap<>();
    Instant now = Instant.now();
    for (RailEdge edge : graph.edges()) {
      RailTrackGeometry geometry = graph.trackGeometry().get(edge.id());
      boolean credited = geometry != null && !geometry.cells().isEmpty();
      boolean trusted =
          credited
              && (captured.contains(edge.id())
                  || (previous != null
                      && !previousIssues.containsKey(edge.id())
                      && geometry.equals(previous.graph().trackGeometry().get(edge.id()))));
      if (!trusted) {
        TrackGeometryIssue earlier = previousIssues.get(edge.id());
        issues.put(
            edge.id(),
            new TrackGeometryIssue(
                TrackGeometryStatus.WAITING, earlier == null ? now : earlier.since()));
      }
    }
    return issues;
  }

  /** 和其他拓扑索引一同预建，避免切换快照时再次在主线程遍历全图的自动闭塞点。 */
  private static Map<EdgeId, List<EdgeId>> subEdgesOf(RailGraph graph) {
    Map<EdgeId, List<EdgeId>> subEdges = new HashMap<>();
    AutoBlockSpans.byNamedEdge(graph)
        .forEach((namedEdge, span) -> subEdges.put(namedEdge, span.subEdges()));
    return Map.copyOf(subEdges);
  }

  /** 取指定图自己的分量索引，供后台比较不同版本，复用不可变图已缓存的结果。 */
  public static RailGraphComponentIndex componentIndexOf(RailGraph graph) {
    return graph instanceof SimpleRailGraph simple
        ? simple.componentIndex()
        : RailGraphComponentIndex.fromGraph(graph);
  }

  /**
   * 切换时把切换前拼好的路网候选交给 {@link RailNetworkCache} 换上：只在准备之后除本次切换外快照版本没动过、传送门连接没变过时换，否则路网照旧由缓存按需重建。
   *
   * <p>还需逐值核对本世界切换前后的有效覆盖：几何核验封锁和自动闭塞区间展开都可能在本次激活时变化，不能只按切换前的版本号接受候选。
   *
   * <p>在发出运行时图变化通知之前换上，收到通知去取路网的（交路路径预热等）直接命中。
   *
   * @param previousVersion 本次切换前的快照版本
   * @param version 本次切换后的快照版本
   */
  private void installPreparedNetwork(
      UUID worldId,
      PreparedSnapshot prepared,
      RailGraph graph,
      long previousVersion,
      long version) {
    if (prepared == null || prepared.network == null || prepared.graph() != graph) {
      return;
    }
    org.fetarute.fetaruteTCAddon.dispatcher.graph.portal.PortalLinkRegistry links = portalLinks;
    if (!crossWorld
        || links == null
        || links != prepared.links
        || !prepared.overrides.equals(edgeOverrides(worldId))) {
      return;
    }
    networkCache.installPrebuilt(prepared.network, previousVersion, version, links.revision());
  }

  /**
   * 把刚激活的快照交给后台执行器预热索引与跨世界路网；轮到时它已被换掉就不再预热。排不上（插件停用中等）时留给第一次查询懒加载。
   *
   * <p>用于切换前没机会准备的路径（启动加载与各命令的同步兜底）；切换前已准备好的图在这里立即返回。
   */
  private void schedulePrewarm(UUID worldId, RailGraph graph) {
    Executor executor = backgroundExecutor;
    if (executor == null || !(graph instanceof SimpleRailGraph simple)) {
      return;
    }
    try {
      executor.execute(
          () -> {
            RailGraphSnapshot current = snapshots.get(worldId);
            if (current == null || current.graph() != graph) {
              return;
            }
            if (!simple.prewarmIndexes()) {
              debugLogger.accept("调度图索引预热失败，第一次查询时再建: world=" + worldId);
            }
            network();
          });
    } catch (RuntimeException ex) {
      debugLogger.accept("调度图索引预热未排上，第一次查询时再建: world=" + worldId + " msg=" + ex.getMessage());
    }
  }

  /**
   * 图激活时报告物理联锁覆盖的可用性。
   *
   * <p>为什么非有不可：{@code cellCoverageAvailable()} 是「车体实际压住哪些区间」这条证据链的**总闸**—— {@code
   * RuntimeDispatchService.livePhysicalEdgeCoverage} 在它为假时一律返回 incomplete， 于是任何以实测覆盖为放行条件的机制（尾部保护释放
   * / Phase 4）都会 fail-closed 到**一个都不放**。
   *
   * <p>而它有两条构建路径，结果天差地别：{@link
   * org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingZoneIndex#from}
   * 走完整图构建， 逐边足迹齐全，索引可用；{@code fromZones} 从持久化快照重建，**按设计只有 Zone、没有逐边足迹， 索引必然为空**。正常重启的服务器走的是后者。
   *
   * <p>构建期特性标志 {@code liveFootprintReverseIndex=true} 只说明代码有这个功能，不说明索引真的建起来了。
   * 缺了这一行，运行时便无法区分这两种状态，依赖该索引的机制可能代码路径俱在、trace 照常输出，却从不触发。
   *
   * <p>每次图激活至多一行，不随 tick 放大。
   */
  private void traceInterlockingCoverage(UUID worldId, RailInterlockingState state) {
    debugLogger.accept(
        "SMART_INTERLOCKING_COVERAGE world="
            + worldId
            + " available="
            + state.available()
            + " cellCoverageAvailable="
            + state.cellCoverageAvailable()
            + " expectedEdges="
            + state.expectedEdges().size()
            + " exactZones="
            + state.exactZoneCount()
            + " indexedZoneCells="
            + state.indexedZoneCellCount()
            + " multiZoneCells="
            + state.multiZoneCellCount());
  }

  private void validateSnapshotActivation(
      UUID worldId, RailGraph graph, PreparedSnapshot prepared) {
    RailGraphSnapshot current = snapshots.get(worldId);
    RailInterlockingState currentState =
        lastActivatedInterlockingStates.getOrDefault(
            worldId,
            current == null
                ? RailInterlockingState.unavailable()
                : interlockingState(current.graph()));
    if (prepared != null && prepared.graph() == graph && prepared.projection.isPresent()) {
      var projection = prepared.projection.get();
      if (projection.previous() == current && projection.state() == currentState) {
        projection.scope().ifPresent(this::checkOccupied);
        return;
      }
    }
    if ((current != null || lastActivatedInterlockingStates.containsKey(worldId))
        && !currentState.sameResourceProjection(interlockingState(graph))) {
      checkOccupied(switchScope(current, currentState, graph));
    }
  }

  private void checkOccupied(GraphSwitchScope scope) {
    snapshotActivationGuard
        .blockingTrain(scope)
        .ifPresent(
            train -> {
              throw new IllegalStateException("仍有列车占用 claim，拒绝切换物理联锁资源投影: train=" + train);
            });
  }

  /**
   * 这次切换涉及的节点和区间。旧图已撤下时（快照失效）区间从上次激活记下的联锁状态读，那张图上的车还占着这些资源。
   *
   * @param current 现在的快照；已撤下时为 {@code null}
   * @param currentState 现在或上次激活的联锁状态
   * @param next 要换上的图
   */
  private static GraphSwitchScope switchScope(
      RailGraphSnapshot current, RailInterlockingState currentState, RailGraph next) {
    Set<NodeId> nodes = new HashSet<>();
    Set<EdgeId> edges = new HashSet<>();
    if (currentState.available()) {
      edges.addAll(currentState.expectedEdges());
    }
    addTrack(next, nodes, edges);
    if (current != null) {
      addTrack(current.graph(), nodes, edges);
    }
    for (EdgeId edge : List.copyOf(edges)) {
      nodes.add(edge.a());
      nodes.add(edge.b());
    }
    return new GraphSwitchScope(nodes, edges, current != null || currentState.available());
  }

  private static void addTrack(RailGraph graph, Set<NodeId> nodes, Set<EdgeId> edges) {
    graph.nodes().forEach(node -> nodes.add(node.id()));
    graph.edges().forEach(edge -> edges.add(edge.id()));
  }

  private static RailInterlockingState interlockingState(RailGraph graph) {
    if (graph instanceof RailGraphInterlockingSupport support) {
      return support.interlockingState();
    }
    return RailInterlockingState.unavailable();
  }

  public Optional<RailGraphSnapshot> getSnapshot(World world) {
    Objects.requireNonNull(world, "world");
    return Optional.ofNullable(snapshots.get(world.getUID()));
  }

  /** 运行时便捷入口：按 worldId 查询内存快照，避免依赖 Bukkit World 实例。 */
  public Optional<RailGraphSnapshot> getSnapshot(UUID worldId) {
    Objects.requireNonNull(worldId, "worldId");
    return Optional.ofNullable(snapshots.get(worldId));
  }

  /**
   * 跨世界设置（{@code graph.cross-world}）与传送门连接。关闭时 {@link #getNetworkSnapshot} 与 {@link #getSnapshot}
   * 完全相同。
   */
  public void configureCrossWorld(
      boolean enabled,
      org.fetarute.fetaruteTCAddon.dispatcher.graph.portal.PortalLinkRegistry links) {
    this.crossWorld = enabled;
    this.portalLinks = links;
    networkCache.reset();
  }

  /**
   * 运行时用的图快照：跨世界开启且有传送门连接时，图是站在这个世界看的全网（节点、边全网，物理联锁本世界）；否则与 {@link #getSnapshot} 相同。
   *
   * <p>只给运行时控车、ETA、出车、编表与交路校验用；建图、持久化、联锁目录等按世界处理的流程仍用 {@link #getSnapshot}， 免得把别的世界的节点写进本世界。
   */
  public Optional<RailGraphSnapshot> getNetworkSnapshot(UUID worldId) {
    return getSnapshot(worldId)
        .map(own -> new RailGraphSnapshot(runtimeGraph(this, worldId, own.graph()), own.builtAt()));
  }

  /**
   * 站在这个世界看的路网；跨世界未开启、没有传送门连接或本世界还没有图时为 {@code null}。
   *
   * <p>调用方一般用 {@link #runtimeGraph}，它在这里返回 {@code null} 时退回本世界的图。
   */
  public RailGraph networkGraph(UUID worldId) {
    if (worldId == null || getSnapshot(worldId).isEmpty()) {
      return null;
    }
    org.fetarute.fetaruteTCAddon.dispatcher.graph.network.RailNetwork network = network();
    // 没有传送门的世界里的列车出不了本世界，仍用本世界的图（最短路记忆、封锁都与原来一致）。
    return network == null || !network.hasPortalIn(worldId) ? null : network.view(worldId);
  }

  /** 运行时用的图：跨世界开启时换成站在本世界看的路网，否则就是本世界的图。 */
  public static RailGraph runtimeGraph(RailGraphService service, UUID worldId, RailGraph own) {
    RailGraph network = service == null ? null : service.networkGraph(worldId);
    return network != null ? network : own;
  }

  /**
   * 运行时控车、占用申请与选台实际查询用的图：{@link #runtimeGraph} 再叠加本世界此刻的运维覆盖；本世界没有图时为空。
   *
   * <p>最短路记忆按“底层图实例 + 此刻被覆盖封锁的边”分开记，预热必须用与运行时同一个底层图实例才能命中；各处解析运行时图应当都走这里。
   */
  public Optional<RailGraph> runtimeQueryGraph(UUID worldId, Instant now) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(now, "now");
    return getSnapshot(worldId)
        .map(
            snapshot -> {
              RailGraph graph = runtimeGraph(this, worldId, snapshot.graph());
              Map<EdgeId, RailEdgeOverrideRecord> overrides = edgeOverrides(worldId);
              return overrides.isEmpty() ? graph : new EdgeOverrideRailGraph(graph, overrides, now);
            });
  }

  /** 交路途经节点所在的世界：先按单个世界找，找不到再看跨世界路网（见 {@link #findCrossWorldPath}）。 */
  public Optional<UUID> findNetworkWorldForPath(List<NodeId> nodes) {
    return findWorldIdForPath(nodes).or(() -> findCrossWorldPath(nodes));
  }

  /**
   * 跨世界开启时，途经节点在路网里是否依次连通；连通则返回起点所在世界（再用 {@link #runtimeGraph} 取路网）。只在单个世界里连通的路径由 {@link
   * #findWorldIdForPath} 负责。
   */
  public Optional<UUID> findCrossWorldPath(List<NodeId> nodes) {
    if (nodes == null || nodes.isEmpty()) {
      return Optional.empty();
    }
    org.fetarute.fetaruteTCAddon.dispatcher.graph.network.RailNetwork network = network();
    if (network == null) {
      return Optional.empty();
    }
    for (int i = 0; i + 1 < nodes.size(); i++) {
      if (!network.connected(nodes.get(i), nodes.get(i + 1))) {
        return Optional.empty();
      }
    }
    return network.worldOf(nodes.get(0));
  }

  /** 两个相邻停靠点之间：单个世界连通，或跨世界路网连通（交路校验用）。 */
  public Optional<UUID> findNetworkWorldForConnectedPair(NodeId from, NodeId to) {
    return findWorldIdForConnectedPair(from, to).or(() -> findCrossWorldPath(List.of(from, to)));
  }

  /** 当前的跨世界路网；未开启或没有可用的传送门连接时为 {@code null}。 */
  private org.fetarute.fetaruteTCAddon.dispatcher.graph.network.RailNetwork network() {
    org.fetarute.fetaruteTCAddon.dispatcher.graph.portal.PortalLinkRegistry links = portalLinks;
    if (!crossWorld || links == null || links.links().isEmpty()) {
      return null;
    }
    // 先读版本再采集输入：采集期间又有变化时，下一次取到的版本对不上，会再判定一次。
    long version = snapshotVersion.get();
    long revision = links.revision();
    org.fetarute.fetaruteTCAddon.dispatcher.graph.network.RailNetwork network =
        networkCache.get(
            version, revision, () -> networkInputs(version, revision, links, null, null));
    return network.hasPortalEdges() ? network : null;
  }

  /**
   * 拼路网的输入：各世界的图（未叠加覆盖）与覆盖快照、传送门连接。
   *
   * @param replacedWorld 换成 {@code replacement} 的世界（切换前准备用）；不换时为 {@code null}
   */
  private RailNetworkCache.Inputs networkInputs(
      long version,
      long revision,
      org.fetarute.fetaruteTCAddon.dispatcher.graph.portal.PortalLinkRegistry links,
      UUID replacedWorld,
      RailGraph replacement) {
    Map<UUID, RailGraph> graphs = new HashMap<>();
    Map<UUID, Map<EdgeId, RailEdgeOverrideRecord>> overrides = new HashMap<>();
    for (Map.Entry<UUID, RailGraphSnapshot> entry : snapshots.entrySet()) {
      graphs.put(entry.getKey(), entry.getValue().graph());
      overrides.put(entry.getKey(), edgeOverrides(entry.getKey()));
    }
    if (replacedWorld != null) {
      graphs.put(replacedWorld, replacement);
      overrides.put(replacedWorld, edgeOverrides(replacedWorld));
    }
    return new RailNetworkCache.Inputs(version, revision, graphs, overrides, links.links());
  }

  /** 返回已加载的图快照数量，用于命令校验/诊断。 */
  public int snapshotCount() {
    return snapshots.size();
  }

  /**
   * 在已加载的快照中查找包含指定路径的世界。
   *
   * <p>路径按相邻节点“可连通”判定：只要两点处于同一连通分量即可；若任一节点缺失则返回 empty。
   */
  public Optional<UUID> findWorldIdForPath(List<NodeId> nodes) {
    if (nodes == null || nodes.size() < 2) {
      return Optional.empty();
    }
    for (Map.Entry<UUID, RailGraphSnapshot> entry : snapshots.entrySet()) {
      UUID worldId = entry.getKey();
      RailGraphSnapshot snapshot = entry.getValue();
      RailGraphComponentIndex index = componentIndexes.get(worldId);
      if (snapshot == null || snapshot.graph() == null || index == null) {
        continue;
      }
      if (pathConnected(index, nodes)) {
        return Optional.of(worldId);
      }
    }
    return Optional.empty();
  }

  /**
   * 在已加载的快照中查找包含指定区间的世界（按连通分量判定）。
   *
   * <p>用于命令侧校验路线是否可达（不触发区块加载）。
   */
  public Optional<UUID> findWorldIdForConnectedPair(NodeId from, NodeId to) {
    Objects.requireNonNull(from, "from");
    Objects.requireNonNull(to, "to");
    for (Map.Entry<UUID, RailGraphSnapshot> entry : snapshots.entrySet()) {
      UUID worldId = entry.getKey();
      RailGraphSnapshot snapshot = entry.getValue();
      RailGraphComponentIndex index = componentIndexes.get(worldId);
      if (snapshot == null || snapshot.graph() == null || index == null) {
        continue;
      }
      if (pairConnected(index, from, to)) {
        return Optional.of(worldId);
      }
    }
    return Optional.empty();
  }

  /**
   * 在已加载的快照中查找包含指定边的世界。
   *
   * <p>用于命令侧校验路线是否可达（不触发区块加载）。
   */
  public Optional<UUID> findWorldIdForEdge(NodeId from, NodeId to) {
    Objects.requireNonNull(from, "from");
    Objects.requireNonNull(to, "to");
    for (Map.Entry<UUID, RailGraphSnapshot> entry : snapshots.entrySet()) {
      RailGraphSnapshot snapshot = entry.getValue();
      if (snapshot == null || snapshot.graph() == null) {
        continue;
      }
      if (edgeExists(snapshot.graph(), from, to)) {
        return Optional.of(entry.getKey());
      }
    }
    return Optional.empty();
  }

  public Optional<RailGraphStaleState> getStaleState(World world) {
    Objects.requireNonNull(world, "world");
    return getStaleState(world.getUID());
  }

  /** 许可提交时只读已发布的状态，不在占用锁内访问 Bukkit 世界。 */
  public Optional<RailGraphStaleState> getStaleState(UUID worldId) {
    return Optional.ofNullable(staleStates.get(worldId));
  }

  private boolean edgeExists(RailGraph graph, NodeId from, NodeId to) {
    // 只检查内存快照，不触发区块加载。
    for (RailEdge edge : graph.edgesFrom(from)) {
      if (edgeConnects(edge, from, to)) {
        return true;
      }
    }
    return false;
  }

  private boolean pathConnected(RailGraphComponentIndex index, List<NodeId> nodes) {
    for (int i = 0; i < nodes.size() - 1; i++) {
      NodeId from = nodes.get(i);
      NodeId to = nodes.get(i + 1);
      if (from == null || to == null) {
        return false;
      }
      if (!pairConnected(index, from, to)) {
        return false;
      }
    }
    return true;
  }

  private boolean pairConnected(RailGraphComponentIndex index, NodeId from, NodeId to) {
    String fromKey = index.componentKey(from);
    String toKey = index.componentKey(to);
    return fromKey != null && fromKey.equals(toKey);
  }

  private boolean edgeConnects(RailEdge edge, NodeId a, NodeId b) {
    // 无向边匹配。
    if (edge == null) {
      return false;
    }
    return (edge.from().equals(a) && edge.to().equals(b))
        || (edge.from().equals(b) && edge.to().equals(a));
  }

  /**
   * 记录快照失效。
   *
   * <p>{@link RailGraphStaleState#snapshotRetained()} 为 true 时只打标记、继续供旧图（变化的节点没有交路在用）；
   * 否则移出内存快照，该世界在重建或恢复前拿不到图。已经移出的快照不会因为后一次"可保留"而回来。
   */
  public void markStale(World world, RailGraphStaleState state) {
    Objects.requireNonNull(world, "world");
    Objects.requireNonNull(state, "state");
    UUID worldId = world.getUID();
    if (state.snapshotRetained() && snapshots.containsKey(worldId)) {
      staleStates.put(worldId, state);
      return;
    }
    snapshots.remove(worldId);
    trackGeometryIssues.remove(worldId);
    TrainPositionResolver.invalidateTrackDistances(worldId);
    unindexedEdgeCache.remove(worldId);
    snapshotVersion.incrementAndGet();
    componentIndexes.remove(worldId);
    staleStates.put(worldId, state.withSnapshotRetained(false));
    fireRuntimeGraphChanged();
  }

  /**
   * 保留旧图期间节点牌子恢复原样（签名与快照重新一致）：内存里的旧图本就与库里的快照相同，只撤掉失效标记，不重载、不让各级缓存作废。
   *
   * @return 是否撤掉了标记；不在供保留旧图时为 false，调用方照旧从库重载
   */
  public boolean clearRetainedStale(World world) {
    Objects.requireNonNull(world, "world");
    UUID worldId = world.getUID();
    if (!isServingRetainedStaleSnapshot(worldId)) {
      return false;
    }
    staleStates.remove(worldId);
    return true;
  }

  /** 正在供保留下来的旧图，而旧图里没有这个节点（失效后新放的节点牌子）。 */
  public boolean isOutsideRetainedStaleSnapshot(UUID worldId, NodeId nodeId) {
    if (nodeId == null || !isServingRetainedStaleSnapshot(worldId)) {
      return false;
    }
    RailGraphSnapshot snapshot = snapshots.get(worldId);
    return snapshot != null && snapshot.graph().findNode(nodeId).isEmpty();
  }

  /** 是否正在供一张已失效但保留下来的旧图。 */
  public boolean isServingRetainedStaleSnapshot(UUID worldId) {
    if (worldId == null) {
      return false;
    }
    RailGraphStaleState state = staleStates.get(worldId);
    return state != null && state.snapshotRetained() && snapshots.containsKey(worldId);
  }

  /**
   * 清空指定世界的内存快照。
   *
   * <p>注意：该方法只影响内存缓存，不会删除 SQL 中的快照记录；若需同时清理持久化数据，应由命令/运维逻辑另行处理。
   *
   * @return 是否存在并成功移除了快照
   */
  public boolean clearSnapshot(World world) {
    Objects.requireNonNull(world, "world");
    UUID worldId = world.getUID();
    staleStates.remove(worldId);
    componentIndexes.remove(worldId);
    TrainPositionResolver.invalidateTrackDistances(worldId);
    unindexedEdgeCache.remove(worldId);
    synchronized (edgeOverrideLock) {
      // 图都没了，待重建的位置也就无所谓封锁：重建出的新图本就按现场建。
      pendingRebuild.remove(worldId);
      edgeOverrideSnapshots.remove(worldId);
    }
    boolean removed = snapshots.remove(worldId) != null;
    trackGeometryIssues.remove(worldId);
    snapshotVersion.incrementAndGet();
    fireRuntimeGraphChanged();
    return removed;
  }

  /** 返回节点所属连通分量的 key（不存在则 empty）。 */
  public Optional<String> componentKey(UUID worldId, NodeId nodeId) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(nodeId, "nodeId");
    RailGraphComponentIndex index = componentIndexes.get(worldId);
    if (index == null) {
      return Optional.empty();
    }
    return Optional.ofNullable(index.componentKey(nodeId));
  }

  /**
   * 返回指定图的连通分量数量。
   *
   * @param graph 调度图实例
   * @return 连通分量数量
   */
  public int componentCount(RailGraph graph) {
    if (graph == null) {
      return 0;
    }
    // 按这张图自己缓存的分量索引算，不依赖按世界的缓存
    return componentIndexOf(graph).componentCount();
  }

  /** 查询某连通分量的 caution 速度覆盖（blocks/s）。 */
  public OptionalDouble componentCautionSpeedBlocksPerSecond(UUID worldId, String componentKey) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(componentKey, "componentKey");
    RailComponentCautionRecord record =
        componentCautions.getOrDefault(worldId, new ConcurrentHashMap<>()).get(componentKey);
    if (record == null) {
      return OptionalDouble.empty();
    }
    return OptionalDouble.of(record.cautionSpeedBlocksPerSecond());
  }

  /** 只查本轮会改变归属的分量。运维可在探索或写库期间加限速，发布前也要按当前值复查。 */
  public void validateComponentCautions(UUID worldId, Set<String> changedKeys) {
    var current = componentCautions.get(worldId);
    if (current == null) {
      return;
    }
    for (String key : changedKeys) {
      if (current.containsKey(key)) {
        throw new IllegalArgumentException("会改变分量限速归属 " + key + "，请先核对该分量的限速");
      }
    }
  }

  /** 写入或更新某连通分量的 caution 速度覆盖（仅更新内存）。 */
  public void putComponentCaution(RailComponentCautionRecord record) {
    Objects.requireNonNull(record, "record");
    componentCautions
        .computeIfAbsent(record.worldId(), ignored -> new ConcurrentHashMap<>())
        .put(record.componentKey(), record);
  }

  /** 删除某连通分量的 caution 速度覆盖（仅更新内存）。 */
  public void deleteComponentCaution(UUID worldId, String componentKey) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(componentKey, "componentKey");
    ConcurrentMap<String, RailComponentCautionRecord> byWorld = componentCautions.get(worldId);
    if (byWorld == null) {
      return;
    }
    byWorld.remove(componentKey);
    if (byWorld.isEmpty()) {
      componentCautions.remove(worldId, byWorld);
    }
  }

  /** 返回指定世界的连通分量 caution 覆盖快照（只读）。 */
  public Map<String, RailComponentCautionRecord> componentCautions(UUID worldId) {
    Objects.requireNonNull(worldId, "worldId");
    return Map.copyOf(componentCautions.getOrDefault(worldId, new ConcurrentHashMap<>()));
  }

  /**
   * 返回指定世界的边运维覆盖快照（只读），供运行时按区间查覆盖。
   *
   * <p>写在有名区间（两端有名节点、中间串着自动闭塞点）上的覆盖，会以同一条记录同时挂在各子区间上；记录本身的 {@code edgeId} 仍是有名区间。列出、清理覆盖请用存储里的原始记录。
   */
  public Map<EdgeId, RailEdgeOverrideRecord> edgeOverrides(UUID worldId) {
    Objects.requireNonNull(worldId, "worldId");
    Map<EdgeId, RailEdgeOverrideRecord> cached = edgeOverrideSnapshots.get(worldId);
    if (cached != null) {
      return cached;
    }
    synchronized (edgeOverrideLock) {
      return edgeOverrideSnapshots.computeIfAbsent(worldId, this::expandedEdgeOverrides);
    }
  }

  /**
   * 原始覆盖加上有名区间覆盖在各子区间上的副本；同一子区间若自己也有覆盖，以它自己的为准。
   *
   * <p>待重建的区间最后叠上手动封锁（保留原有的限速等字段），见 {@link #pendingRebuildBlockedEdges}。
   */
  private Map<EdgeId, RailEdgeOverrideRecord> expandedEdgeOverrides(UUID worldId) {
    Set<EdgeId> blocked = new HashSet<>(pendingRebuildBlockedEdges(worldId));
    blocked.addAll(trackGeometryBlockedEdges(worldId));
    return expandedEdgeOverrides(
        worldId, autoBlockSubEdges.getOrDefault(worldId, Map.of()), blocked);
  }

  /** 在后台按候选图的足迹和自动闭塞子段展开覆盖，不修改运行时缓存。只撤下本次获准解除的待重建封锁。 */
  public Map<EdgeId, RailEdgeOverrideRecord> candidateEdgeOverrides(
      UUID worldId, PreparedSnapshot next, Set<EdgeId> captured, Set<PendingRebuildCell> released) {
    var remaining =
        pendingRebuildCells(worldId).stream()
            .filter(entry -> !released.contains(entry))
            .map(PendingRebuildCell::cell)
            .toList();
    Set<EdgeId> blocked = new HashSet<>();
    if (verifyTrackGeometry) {
      blocked.addAll(nextGeometryIssues(worldId, next.graph, captured).keySet());
      expandBlockedSpans(next.subEdges, blocked);
    }
    blocked.addAll(edgesAffectedByCells(next.graph, next.subEdges, remaining));
    return expandedEdgeOverrides(worldId, next.subEdges, blocked);
  }

  private Map<EdgeId, RailEdgeOverrideRecord> expandedEdgeOverrides(
      UUID worldId, Map<EdgeId, List<EdgeId>> spans, Set<EdgeId> pendingBlocked) {
    Map<EdgeId, RailEdgeOverrideRecord> raw =
        edgeOverrides.getOrDefault(worldId, new ConcurrentHashMap<>());
    if (spans.isEmpty() && pendingBlocked.isEmpty()) {
      return Map.copyOf(raw);
    }
    Map<EdgeId, RailEdgeOverrideRecord> expanded = new HashMap<>();
    raw.forEach(
        (edgeId, record) ->
            spans
                .getOrDefault(edgeId, List.of())
                .forEach(subEdge -> expanded.put(subEdge, record)));
    expanded.putAll(raw);
    for (EdgeId edgeId : pendingBlocked) {
      expanded.put(edgeId, blockedForPendingRebuild(worldId, edgeId, expanded.get(edgeId)));
    }
    return Map.copyOf(expanded);
  }

  /** 几何未认证的子区间扩展为整个有名区间，避免同一旧曲线的其他闭塞点继续取得授权。 */
  public Set<EdgeId> trackGeometryBlockedEdges(UUID worldId) {
    Set<EdgeId> blocked = new java.util.HashSet<>(trackGeometryIssues(worldId).keySet());
    expandBlockedSpans(autoBlockSubEdges.getOrDefault(worldId, Map.of()), blocked);
    return Set.copyOf(blocked);
  }

  private static void expandBlockedSpans(Map<EdgeId, List<EdgeId>> spans, Set<EdgeId> blocked) {
    spans.forEach(
        (named, subs) -> {
          if (subs.stream().anyMatch(blocked::contains)) {
            blocked.add(named);
            blocked.addAll(subs);
          }
        });
  }

  /** 在原有覆盖上叠一层手动封锁；没有覆盖时新建一条只封锁的记录。 */
  private static RailEdgeOverrideRecord blockedForPendingRebuild(
      UUID worldId, EdgeId edgeId, RailEdgeOverrideRecord existing) {
    if (existing == null) {
      return new RailEdgeOverrideRecord(
          worldId,
          edgeId,
          OptionalDouble.empty(),
          OptionalDouble.empty(),
          Optional.empty(),
          true,
          Optional.empty(),
          Instant.EPOCH);
    }
    return new RailEdgeOverrideRecord(
        existing.worldId(),
        existing.edgeId(),
        existing.speedLimitBlocksPerSecond(),
        existing.tempSpeedLimitBlocksPerSecond(),
        existing.tempSpeedLimitUntil(),
        true,
        existing.blockedUntil(),
        existing.updatedAt());
  }

  /** 一个方块与生效图的关系。 */
  public enum CellPlacement {
    /** 落在足迹进了方块索引的区间上：可以只封锁这些区间。 */
    INDEXED,
    /** 不在索引里，但可能落在足迹没进索引的区间上：判不了。 */
    MAY_TOUCH_UNINDEXED,
    /** 与生效图里的任何区间都无关。 */
    OFF_GRAPH
  }

  /** 几何上界的余量（格）：节点位置到轨道路径的距离与取整误差。 */
  public static final double UNINDEXED_REACH_MARGIN_BLOCKS = 2.0;

  /**
   * 方块与生效图的关系：先查方块索引；查不到时，足迹没进索引的区间（不完整取证建的）只能用几何上界判断——长 L 的区间上任一点离较近一端不超过 L/2，离两端都超过
   * L/2（加余量）的方块一定不在它上面。
   *
   * <p>生效图没有方块索引时，所有区间都按没进索引处理。世界没有生效图时为 {@link CellPlacement#OFF_GRAPH}。
   */
  public CellPlacement placementOf(UUID worldId, RailFootprintCell cell) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(cell, "cell");
    RailGraphSnapshot snapshot = snapshots.get(worldId);
    if (snapshot == null) {
      return CellPlacement.OFF_GRAPH;
    }
    Optional<RailInterlockingState> index = cellIndexOf(snapshot.graph());
    if (index.isPresent() && !index.get().edgesForCell(cell).isEmpty()) {
      return CellPlacement.INDEXED;
    }
    var graph = snapshot.graph();
    var missing = unindexedEdgeCache.get(worldId);
    if (missing == null || missing.graph() != graph) {
      missing = UnindexedEdges.of(graph);
      unindexedEdgeCache.put(worldId, missing);
    }
    return missing.mayTouch(cell) ? CellPlacement.MAY_TOUCH_UNINDEXED : CellPlacement.OFF_GRAPH;
  }

  /** 区间的足迹是否进了生效图的方块索引。 */
  public boolean isEdgeIndexed(UUID worldId, EdgeId edgeId) {
    Objects.requireNonNull(edgeId, "edgeId");
    var snapshot = snapshots.get(worldId);
    return snapshot != null
        && cellIndexOf(snapshot.graph())
            .map(
                state ->
                    state
                        .footprintCellsByEdge()
                        .containsKey(EdgeId.undirected(edgeId.a(), edgeId.b())))
            .orElse(false);
  }

  /** 缺足迹时沿用原先两端各半条边加余量的保守判定。只保存坐标值，避免持有可变的 Vector。 */
  private record Reach(double x, double y, double z, double squared) {
    boolean contains(RailFootprintCell cell) {
      double dx = x - (cell.x() + 0.5);
      double dy = y - (cell.y() + 0.5);
      double dz = z - (cell.z() + 0.5);
      return dx * dx + dy * dy + dz * dz <= squared;
    }
  }

  private record UnindexedEdges(RailGraph graph, List<Reach> ranges) {
    static UnindexedEdges of(RailGraph graph) {
      var indexed =
          cellIndexOf(graph).map(state -> state.footprintCellsByEdge().keySet()).orElse(Set.of());
      var ranges = new java.util.ArrayList<Reach>();
      for (var edge : graph.edges()) {
        if (indexed.contains(edge.id())) {
          continue;
        }
        double reach = edge.lengthBlocks() / 2.0 + UNINDEXED_REACH_MARGIN_BLOCKS;
        for (var id : List.of(edge.from(), edge.to())) {
          graph
              .findNode(id)
              .map(RailNode::worldPosition)
              .ifPresent(v -> ranges.add(new Reach(v.getX(), v.getY(), v.getZ(), reach * reach)));
        }
      }
      return new UnindexedEdges(graph, List.copyOf(ranges));
    }

    boolean mayTouch(RailFootprintCell cell) {
      for (var range : ranges) {
        if (range.contains(cell)) {
          return true;
        }
      }
      return false;
    }
  }

  /**
   * 记下待重建的位置，生效图里足迹含这些方块的区间立即按封锁处理。
   *
   * @return 是否有新方块（没有时不作废任何缓存：TCC 拖动节点会连续触发很多次同样的位置）
   */
  public boolean markPendingRebuild(UUID worldId, Collection<PendingRebuildCell> cells) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(cells, "cells");
    return addPending(worldId, cells).changed();
  }

  /** 在写入点记录版本交接。只有本次写入的准确前后版本可交给观察中的区间，不能凭版本差猜测变更来源。 */
  private record PendingChange(long before, long after) {
    boolean changed() {
      return before != after;
    }
  }

  private PendingChange addPending(UUID worldId, Collection<PendingRebuildCell> cells) {
    synchronized (edgeOverrideLock) {
      if (!pendingRebuild
          .computeIfAbsent(worldId, ignored -> ConcurrentHashMap.newKeySet())
          .addAll(cells)) {
        long version = snapshotVersion.get();
        return new PendingChange(version, version);
      }
      edgeOverrideSnapshots.remove(worldId);
      long before = snapshotVersion.getAndIncrement();
      return new PendingChange(before, before + 1);
    }
  }

  /** 已经落到原图上的单次轨道编辑。来源版本、全局图版本和失效记录分别核对，不能相互代替。 */
  public record TrackEdit(
      UUID world,
      long epoch,
      long before,
      long after,
      Optional<RailGraphStaleState> previous,
      RailGraphStaleState stale,
      Set<RailFootprintCell> cells) {
    public TrackEdit {
      cells = Set.copyOf(cells);
    }
  }

  /** 主线程同步封锁已定位的轨道，随后才允许通知观察者。缺失来源、旧图被移出时不给出可沿用的凭据。 */
  public TrackEdit blockEditedTrack(
      UUID worldId,
      long epoch,
      Collection<PendingRebuildCell> indexed,
      RailGraphStaleState stale,
      Collection<RailFootprintCell> cells) {
    if (!stale.snapshotRetained() || indexed.isEmpty() || !snapshots.containsKey(worldId)) {
      throw new IllegalStateException("改轨时生效图已失效");
    }
    var change = addPending(worldId, indexed);
    var previous = staleStates.put(worldId, stale);
    return new TrackEdit(
        worldId,
        epoch,
        change.before(),
        change.after(),
        Optional.ofNullable(previous),
        stale,
        Set.copyOf(cells));
  }

  /**
   * 节点牌子按原样回到生效图里的位置（或新放后又拆掉）：撤掉这块牌子引起的待重建位置。
   *
   * @return 是否撤掉了方块
   */
  public boolean liftPendingRebuild(UUID worldId, NodeId cause) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(cause, "cause");
    return removePendingIf(worldId, cell -> cell.cause().filter(cause::equals).isPresent());
  }

  /**
   * 换图前在后台核准重走或确已离图的位置。刷新会把没有找到锚点的牌子也放进探索图， 因此必须用实际测得的邻边确认本轮走到了牌子。不能定位的封锁会阻止换图。
   *
   * @param explored 未合并旧边的本轮探索图。缺失时只清理确已离图的位置
   */
  public static Set<PendingRebuildCell> planReleases(
      RailGraph next, Optional<RailGraph> explored, Set<PendingRebuildCell> pending) {
    if (pending.isEmpty()) {
      return Set.of();
    }
    var walked = explored.flatMap(RailGraphService::cellIndexOf);
    var index = cellIndexOf(next);
    var missing = UnindexedEdges.of(next);
    Set<PendingRebuildCell> released = new HashSet<>();
    for (var entry : pending) {
      var cell = entry.cell();
      // 平交处即便能查到一条边，也不能排除另一条缺足迹的边经过这里。
      if (missing.mayTouch(cell)) {
        throw new IllegalStateException("新图不能定位待重建封锁，请完整重扫 " + cell);
      }
      var retained = index.map(state -> state.edgesForCell(cell)).orElse(Set.of());
      if (retained.isEmpty()) {
        released.add(entry);
      } else if (walked.filter(state -> state.edgesForCell(cell).containsAll(retained)).isPresent()
          && entry
              .cause()
              .filter(
                  id ->
                      next.findNode(id).isPresent()
                          && explored.orElseThrow().edgesFrom(id).isEmpty())
              .isEmpty()) {
        released.add(entry);
      }
    }
    return Set.copyOf(released);
  }

  /** 按后台已提交的解封清单更新内存。不得对未包含在事务中的旁线封锁重新做推断。 */
  public void applyReleases(UUID worldId, Set<PendingRebuildCell> released) {
    if (!released.isEmpty()) {
      removePendingIf(worldId, released::contains);
    }
  }

  private boolean removePendingIf(
      UUID worldId, java.util.function.Predicate<PendingRebuildCell> predicate) {
    synchronized (edgeOverrideLock) {
      Set<PendingRebuildCell> cells = pendingRebuild.get(worldId);
      if (cells == null) {
        return false;
      }
      boolean changed = cells.removeIf(predicate);
      if (cells.isEmpty()) {
        pendingRebuild.remove(worldId);
      }
      if (changed) {
        edgeOverrideSnapshots.remove(worldId);
        snapshotVersion.incrementAndGet();
      }
      return changed;
    }
  }

  /** 当前待重建的位置（快照）。 */
  public Set<PendingRebuildCell> pendingRebuildCells(UUID worldId) {
    Objects.requireNonNull(worldId, "worldId");
    Set<PendingRebuildCell> cells = pendingRebuild.get(worldId);
    return cells == null ? Set.of() : Set.copyOf(cells);
  }

  /**
   * 待重建的位置能否都按区间封锁：没有一个可能落在足迹没进索引的区间上。为假时只封锁区间不安全，调用方须让整张图失效。
   *
   * <p>没有生效图时为真：没有区间可封锁，也就无所谓漏封。
   */
  public boolean pendingRebuildLocatable(UUID worldId) {
    for (PendingRebuildCell cell : pendingRebuildCells(worldId)) {
      if (placementOf(worldId, cell.cell()) == CellPlacement.MAY_TOUCH_UNINDEXED) {
        return false;
      }
    }
    return true;
  }

  /** 图的方块到区间索引；没有索引（旧版图、不完整取证）时为空。 */
  public static Optional<RailInterlockingState> cellIndexOf(RailGraph graph) {
    if (graph instanceof RailGraphInterlockingSupport support
        && support.interlockingState().cellCoverageAvailable()) {
      return Optional.of(support.interlockingState());
    }
    return Optional.empty();
  }

  /**
   * 运维视角下待重建而封锁的区间：直连区间照列，有名区间只列两端有名节点组成的那一条。
   *
   * <p>给告警计数、{@code /fta graph info}、{@code edge get}、{@code edge block list} 用。
   */
  public Set<EdgeId> pendingRebuildBlockedOperatorEdges(UUID worldId) {
    Set<EdgeId> runtime = pendingRebuildBlockedEdges(worldId);
    if (runtime.isEmpty()) {
      return Set.of();
    }
    Set<EdgeId> subEdges = new java.util.HashSet<>();
    autoBlockSubEdges.getOrDefault(worldId, Map.of()).values().forEach(subEdges::addAll);
    Set<EdgeId> operator = new java.util.HashSet<>(runtime);
    operator.removeAll(subEdges);
    return Set.copyOf(operator);
  }

  /**
   * 生效图里待重建而封锁的区间：足迹含待重建位置的区间；属于有名区间时连同整段的全部子区间，以及两端有名节点组成的那条合成区间 （运维命令与对外 API 按它查封锁）。
   *
   * <p>只看方块索引：可能落在没进索引的区间上的位置在这里封不到，调用方须先用 {@link #pendingRebuildLocatable} 确认，否则让整张图失效。
   */
  public Set<EdgeId> pendingRebuildBlockedEdges(UUID worldId) {
    Objects.requireNonNull(worldId, "worldId");
    return edgesAffectedByCells(
        worldId, pendingRebuildCells(worldId).stream().map(PendingRebuildCell::cell).toList());
  }

  /**
   * 查询位置涉及的全部区间，自动闭塞子区间扩展为整个有名区间。
   *
   * <p>与待重建封锁共用同一映射，编辑许可检查不需要先修改封锁状态。足迹不完整的位置仍须通过 {@link #placementOf} 识别，不能把这里的空集合当作无影响证明。
   *
   * @param worldId 生效图所属世界
   * @param cells 待查询的轨道位置
   * @return 子区间与运维合成区间标识
   */
  public Set<EdgeId> edgesAffectedByCells(UUID worldId, Collection<RailFootprintCell> cells) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(cells, "cells");
    RailGraphSnapshot snapshot = snapshots.get(worldId);
    return snapshot == null
        ? Set.of()
        : edgesAffectedByCells(
            snapshot.graph(), autoBlockSubEdges.getOrDefault(worldId, Map.of()), cells);
  }

  private static Set<EdgeId> edgesAffectedByCells(
      RailGraph graph, Map<EdgeId, List<EdgeId>> spans, Collection<RailFootprintCell> cells) {
    if (cells.isEmpty()) {
      return Set.of();
    }
    Optional<RailInterlockingState> index = cellIndexOf(graph);
    if (index.isEmpty()) {
      return Set.of();
    }
    RailInterlockingState state = index.get();
    Map<EdgeId, EdgeId> namedBySub = new HashMap<>();
    spans.forEach((named, subs) -> subs.forEach(sub -> namedBySub.put(sub, named)));
    Set<EdgeId> blocked = new java.util.HashSet<>();
    for (RailFootprintCell cell : cells) {
      for (EdgeId edgeId : state.edgesForCell(cell)) {
        EdgeId named = namedBySub.get(edgeId);
        if (named == null) {
          blocked.add(edgeId);
        } else {
          blocked.add(named);
          blocked.addAll(spans.getOrDefault(named, List.of(edgeId)));
        }
      }
    }
    return Set.copyOf(blocked);
  }

  /** 查询某条边的运维覆盖。 */
  public Optional<RailEdgeOverrideRecord> getEdgeOverride(UUID worldId, EdgeId edgeId) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(edgeId, "edgeId");
    EdgeId normalized = EdgeId.undirected(edgeId.a(), edgeId.b());
    return Optional.ofNullable(
        edgeOverrides.getOrDefault(worldId, new ConcurrentHashMap<>()).get(normalized));
  }

  /** 写入或更新某条边的运维覆盖（仅更新内存）。 */
  public void putEdgeOverride(RailEdgeOverrideRecord override) {
    Objects.requireNonNull(override, "override");
    EdgeId normalized = EdgeId.undirected(override.edgeId().a(), override.edgeId().b());
    synchronized (edgeOverrideLock) {
      edgeOverrides
          .computeIfAbsent(override.worldId(), ignored -> new ConcurrentHashMap<>())
          .put(normalized, override);
      edgeOverrideSnapshots.remove(override.worldId());
      snapshotVersion.incrementAndGet();
    }
    fireRuntimeGraphChanged();
  }

  /** 删除某条边的运维覆盖（仅更新内存）。 */
  public void deleteEdgeOverride(UUID worldId, EdgeId edgeId) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(edgeId, "edgeId");
    EdgeId normalized = EdgeId.undirected(edgeId.a(), edgeId.b());
    synchronized (edgeOverrideLock) {
      ConcurrentMap<EdgeId, RailEdgeOverrideRecord> byWorld = edgeOverrides.get(worldId);
      if (byWorld == null) {
        return;
      }
      byWorld.remove(normalized);
      if (byWorld.isEmpty()) {
        edgeOverrides.remove(worldId, byWorld);
      }
      edgeOverrideSnapshots.remove(worldId);
      snapshotVersion.incrementAndGet();
    }
    fireRuntimeGraphChanged();
  }

  /**
   * 计算某条边的“当前有效限速”（blocks/s）。
   *
   * <p>规则：
   *
   * <ul>
   *   <li>base = edge.baseSpeedLimit &gt; 0 ? edge.baseSpeedLimit : default
   *   <li>normal = override.speedLimit ? override.speedLimit : base
   *   <li>effective = min(normal, override.tempSpeedLimit(if active))
   * </ul>
   */
  public double effectiveSpeedLimitBlocksPerSecond(
      UUID worldId, RailEdge edge, Instant now, double defaultSpeedBlocksPerSecond) {
    return effectiveSpeedLimitBlocksPerSecond(worldId, edge, now, defaultSpeedBlocksPerSecond, 1.0);
  }

  /**
   * 同 {@link #effectiveSpeedLimitBlocksPerSecond(UUID, RailEdge, Instant, double)}，另按倍率放宽或压低限速：大于 1
   * 是晚点追赶，小于 1 是叫来的车追近前车时按需降速。
   *
   * <p>放宽只放<b>写明了的线路限速</b>：边基础限速（牌子写的）或永久限速覆盖，也就是编表按它算表定时分的那个数。 不放宽的有三类：没写限速、按默认速度走的边——没有证据说它扛得住更快；
   * 临时限速——施工、限行是运维硬约束；以及不经过这里的进站限速、CAUTION 与信号给出的速度。压低则作用于算完的边限速（含默认速度与临时限速）。
   *
   * @param lineSpeedFactor 限速倍率；等于 1 或非有限值、非正值时按 1
   */
  public double effectiveSpeedLimitBlocksPerSecond(
      UUID worldId,
      RailEdge edge,
      Instant now,
      double defaultSpeedBlocksPerSecond,
      double lineSpeedFactor) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(edge, "edge");
    Objects.requireNonNull(now, "now");
    if (!Double.isFinite(defaultSpeedBlocksPerSecond) || defaultSpeedBlocksPerSecond <= 0.0) {
      throw new IllegalArgumentException("defaultSpeedBlocksPerSecond 必须为正数");
    }
    double factor =
        Double.isFinite(lineSpeedFactor) && lineSpeedFactor > 1.0 ? lineSpeedFactor : 1.0;
    double slowdown =
        Double.isFinite(lineSpeedFactor) && lineSpeedFactor > 0.0 && lineSpeedFactor < 1.0
            ? lineSpeedFactor
            : 1.0;

    double baseFromEdge = edge.baseSpeedLimit();
    boolean baseWritten = Double.isFinite(baseFromEdge) && baseFromEdge > 0.0;
    double base = baseWritten ? baseFromEdge * factor : defaultSpeedBlocksPerSecond;

    EdgeId edgeId = edge.id();
    if (edgeId == null) {
      return base * slowdown;
    }
    EdgeId normalized = EdgeId.undirected(edgeId.a(), edgeId.b());
    RailEdgeOverrideRecord override = edgeOverrides(worldId).get(normalized);
    double effective = base;
    if (override != null && override.speedLimitBlocksPerSecond().isPresent()) {
      effective = override.speedLimitBlocksPerSecond().getAsDouble() * factor;
    }
    if (override != null && override.isTempSpeedActive(now)) {
      effective = Math.min(effective, override.tempSpeedLimitBlocksPerSecond().getAsDouble());
    }
    if (!Double.isFinite(effective) || effective <= 0.0) {
      return base * slowdown;
    }
    return effective * slowdown;
  }

  public Map<UUID, RailGraphSnapshot> snapshotAll() {
    return Map.copyOf(snapshots);
  }

  /**
   * 从存储后端加载每个世界的持久化调度图到内存。
   *
   * <p>若某世界没有快照记录，将跳过加载。读库、组装图与切换都在调用线程上同步做（启动时用）；运行时重载用 {@link #reloadFromStorage}。
   */
  public void loadFromStorage(StorageProvider provider, java.util.List<World> worlds) {
    Objects.requireNonNull(provider, "provider");
    Objects.requireNonNull(worlds, "worlds");
    for (World world : worlds) {
      if (world == null) {
        continue;
      }
      if (graphWriteInProgress(world.getUID())) {
        continue;
      }
      StoredGraph stored = readStoredGraph(provider, world.getUID());
      if (stored != null) {
        activateStored(stored, stored.build(), null);
      }
    }
  }

  /**
   * 运行时从库重载一个世界的调度图（牌子签名恢复一致后）。
   *
   * <p>读库仍在调用线程（主线程）上做。设了后台执行器（{@link #setBackgroundExecutor}）且给了主线程执行器时，组装图与切换前准备 （{@link
   * #prepareSnapshot}）交给后台，回到主线程时本世界的快照与失效状态都没变才切换；变过（期间建图命令换了图、牌子又改了等）就放弃这次重载，
   * 以那次变化为准。没有执行器或交不出去时与 {@link #loadFromStorage} 一样同步做。
   *
   * @param mainThread 回到主线程的执行器；{@code null} 时同步做
   * @param afterLoad 处理结束（切换了、放弃了或库里没有可用快照）后在主线程调用
   */
  public void reloadFromStorage(
      StorageProvider provider, World world, Executor mainThread, Runnable afterLoad) {
    Objects.requireNonNull(provider, "provider");
    Objects.requireNonNull(world, "world");
    Objects.requireNonNull(afterLoad, "afterLoad");
    UUID worldId = world.getUID();
    if (graphWriteInProgress(worldId)) {
      afterLoad.run();
      return;
    }
    StoredGraph stored = readStoredGraph(provider, worldId);
    if (stored == null) {
      afterLoad.run();
      return;
    }
    Executor background = backgroundExecutor;
    Executor main = mainThread;
    if (background != null && main != null) {
      RailGraphSnapshot snapshotBefore = snapshots.get(worldId);
      RailGraphStaleState staleBefore = staleStates.get(worldId);
      try {
        background.execute(
            () -> {
              Runnable back;
              try {
                RailGraph graph = stored.build();
                PreparedSnapshot prepared = prepareSnapshot(worldId, graph);
                back =
                    () -> {
                      if (!graphWriteInProgress(worldId)
                          && snapshots.get(worldId) == snapshotBefore
                          && staleStates.get(worldId) == staleBefore) {
                        activateStored(stored, graph, prepared);
                      } else {
                        debugLogger.accept("从库重载期间调度图或失效状态有变，放弃这次重载: world=" + worldId);
                      }
                    };
              } catch (Throwable ex) {
                back = () -> debugLogger.accept("从库重载调度图失败: world=" + worldId + " msg=" + ex);
              }
              Runnable finish = back;
              try {
                main.execute(
                    () -> {
                      try {
                        finish.run();
                      } finally {
                        afterLoad.run();
                      }
                    });
              } catch (RuntimeException ex) {
                debugLogger.accept("从库重载调度图回不到主线程，放弃: world=" + worldId);
              }
            });
        return;
      } catch (RuntimeException ex) {
        debugLogger.accept("从库重载调度图交不出后台，改为同步: world=" + worldId);
      }
    }
    activateStored(stored, stored.build(), null);
    afterLoad.run();
  }

  /** 从库里读出的建图节点、区间和待重建状态；允许可定位的局部失效继续供图。 */
  private record StoredGraph(
      UUID worldId,
      java.util.List<RailNodeRecord> nodes,
      java.util.List<RailEdgeRecord> edges,
      Optional<RailInterlockingSnapshotRecord> interlocking,
      Instant builtAt,
      Set<PendingRebuildCell> pendingCells,
      Optional<RailGraphStaleState> staleState) {

    /** 组装图：只读记录，可在后台线程调用。 */
    RailGraph build() {
      return buildGraphFromRecords(nodes, edges, interlocking);
    }
  }

  private void activateStored(StoredGraph stored, RailGraph graph, PreparedSnapshot prepared) {
    try {
      restorePendingRebuild(stored.worldId(), stored.pendingCells());
      activateSnapshot(stored.worldId(), graph, stored.builtAt(), true, prepared, Set.of());
      if (!pendingRebuildLocatable(stored.worldId())) {
        stored.staleState().ifPresent(state -> evictOnLoad(stored.worldId(), state));
        return;
      }
      stored
          .staleState()
          .ifPresent(state -> staleStates.put(stored.worldId(), state.withSnapshotRetained(true)));
    } catch (IllegalStateException exception) {
      debugLogger.accept(
          "持久化调度图未激活，旧联锁投影保持生效: world=" + stored.worldId() + " msg=" + exception.getMessage());
    }
  }

  /**
   * 读一个世界的运维覆盖、分量限速与调度图记录，并核对节点签名。
   *
   * <p>运维覆盖与分量限速当场换进内存；按建图节点验证快照，能定位的变化随记录携带，无法定位或无法读取待重建状态时移出快照。
   *
   * @return 可以组装并切换的记录；库里没有快照或已失效时为 {@code null}
   */
  private StoredGraph readStoredGraph(StorageProvider provider, UUID worldId) {
    RailNodeRepository nodeRepo = provider.railNodes();
    RailEdgeRepository edgeRepo = provider.railEdges();
    RailEdgeOverrideRepository overrideRepo = provider.railEdgeOverrides();
    RailComponentCautionRepository cautionRepo = provider.railComponentCautions();
    RailGraphSnapshotRepository snapshotRepo = provider.railGraphSnapshots();
    RailInterlockingSnapshotRepository interlockingSnapshotRepo =
        provider.railInterlockingSnapshots();
    try {
      ConcurrentMap<EdgeId, RailEdgeOverrideRecord> overridesById = new ConcurrentHashMap<>();
      for (RailEdgeOverrideRecord override : overrideRepo.listByWorld(worldId)) {
        if (override == null || override.edgeId() == null) {
          continue;
        }
        EdgeId normalized = EdgeId.undirected(override.edgeId().a(), override.edgeId().b());
        overridesById.put(normalized, override);
      }
      synchronized (edgeOverrideLock) {
        if (!overridesById.isEmpty()) {
          edgeOverrides.put(worldId, overridesById);
        } else {
          edgeOverrides.remove(worldId);
        }
        edgeOverrideSnapshots.remove(worldId);
        snapshotVersion.incrementAndGet();
      }
    } catch (Exception ex) {
      debugLogger.accept("读取 rail_edge_overrides 失败: world=" + worldId + " msg=" + ex.getMessage());
    }

    try {
      ConcurrentMap<String, RailComponentCautionRecord> byKey = new ConcurrentHashMap<>();
      for (RailComponentCautionRecord record : cautionRepo.listByWorld(worldId)) {
        if (record == null || record.componentKey() == null || record.componentKey().isBlank()) {
          continue;
        }
        byKey.put(record.componentKey(), record);
      }
      if (!byKey.isEmpty()) {
        componentCautions.put(worldId, byKey);
      } else {
        componentCautions.remove(worldId);
      }
    } catch (Exception ex) {
      debugLogger.accept(
          "读取 rail_component_cautions 失败: world=" + worldId + " msg=" + ex.getMessage());
    }

    Optional<RailGraphSnapshotRecord> snapshotOpt = snapshotRepo.findByWorld(worldId);
    if (snapshotOpt.isEmpty()) {
      return null;
    }
    RailGraphSnapshotRecord snapshot = snapshotOpt.get();
    java.util.List<RailNodeRecord> nodeRecords = nodeRepo.listByWorld(worldId);
    String currentSignature = RailGraphSignature.signatureForNodes(nodeRecords);
    Optional<Set<PendingRebuildCell>> pendingCells = readPendingRebuild(provider, worldId);
    Optional<java.util.List<RailNodeRecord>> builtNodes =
        readBuiltNodes(provider, worldId, snapshot);
    boolean signatureMatches =
        snapshot.nodeSignature().isEmpty()
            || currentSignature.isEmpty()
            || snapshot.nodeSignature().equals(currentSignature);
    RailGraphStaleState staleState =
        new RailGraphStaleState(
            snapshot.builtAt(),
            snapshot.nodeSignature(),
            currentSignature,
            snapshot.nodeCount(),
            snapshot.edgeCount(),
            nodeRecords.size());
    if (pendingCells.isEmpty()) {
      // 读不到待重建的位置：不知道哪里该封锁。
      evictOnLoad(worldId, staleState);
      return null;
    }
    if (builtNodes.isEmpty()) {
      // 旧库没有建图时的节点：节点牌子改过就无从知道改在哪里，按旧做法整图失效。
      boolean legacyStale =
          snapshot.nodeSignature().isEmpty()
              ? !currentSignature.isEmpty() && snapshot.nodeCount() != nodeRecords.size()
              : !signatureMatches;
      if (legacyStale) {
        evictOnLoad(worldId, staleState);
        return null;
      }
    }

    java.util.List<RailEdgeRecord> edgeRecords = edgeRepo.listByWorld(worldId);
    Optional<RailInterlockingSnapshotRecord> interlockingSnapshot = Optional.empty();
    try {
      interlockingSnapshot = interlockingSnapshotRepo.findByWorld(worldId);
    } catch (Exception ex) {
      debugLogger.accept(
          "读取 rail_interlocking_snapshots 失败，已按 fail-closed 加载: world="
              + worldId
              + " msg="
              + ex.getMessage());
    }
    if (snapshot.nodeSignature().isEmpty() && !currentSignature.isEmpty()) {
      RailGraphSnapshotRecord updated =
          new RailGraphSnapshotRecord(
              worldId,
              snapshot.builtAt(),
              snapshot.nodeCount(),
              snapshot.edgeCount(),
              currentSignature);
      try {
        snapshotRepo.save(updated);
        snapshot = updated;
      } catch (Exception ex) {
        debugLogger.accept(
            "写入 rail_graph_snapshots.node_signature 失败: world="
                + worldId
                + " msg="
                + ex.getMessage());
      }
    }
    if (builtNodes.isEmpty()) {
      // 签名一致时补存建图节点，以便之后定位牌子变化。
      backfillBuiltNodes(provider, worldId, nodeRecords);
    }
    return new StoredGraph(
        worldId,
        builtNodes.orElse(nodeRecords),
        edgeRecords,
        interlockingSnapshot,
        snapshot.builtAt(),
        pendingCells.get(),
        !signatureMatches || !pendingCells.get().isEmpty()
            ? Optional.of(staleState)
            : Optional.empty());
  }

  /** 载入时判为失效：不供图，记下失效状态。 */
  private void evictOnLoad(UUID worldId, RailGraphStaleState state) {
    snapshots.remove(worldId);
    trackGeometryIssues.remove(worldId);
    TrainPositionResolver.invalidateTrackDistances(worldId);
    unindexedEdgeCache.remove(worldId);
    componentIndexes.remove(worldId);
    snapshotVersion.incrementAndGet();
    staleStates.put(worldId, state.withSnapshotRetained(false));
  }

  /** 库里的待重建位置；读不到时为空（调用方按判不了处理）。 */
  private Optional<Set<PendingRebuildCell>> readPendingRebuild(
      StorageProvider provider, UUID worldId) {
    try {
      return Optional.of(Set.copyOf(provider.railPendingRebuildCells().listByWorld(worldId)));
    } catch (Exception ex) {
      debugLogger.accept("读取待重建位置失败: world=" + worldId + " msg=" + ex.getMessage());
      return Optional.empty();
    }
  }

  /**
   * 库里建图时的节点；旧库没有、读不到、或与快照签名对不上（不是同一次建图写的）时为空。
   *
   * <p>快照签名被写成"未同步"（写库失败过）时也对不上：库里的节点不可信，按旧做法处理。
   */
  private Optional<java.util.List<RailNodeRecord>> readBuiltNodes(
      StorageProvider provider, UUID worldId, RailGraphSnapshotRecord snapshot) {
    if (snapshot.nodeSignature().isEmpty()) {
      return Optional.empty();
    }
    try {
      java.util.List<RailNodeRecord> built = provider.railSnapshotNodes().listByWorld(worldId);
      if (built.isEmpty()
          || !RailGraphSignature.signatureForNodes(built).equals(snapshot.nodeSignature())) {
        return Optional.empty();
      }
      return Optional.of(built);
    } catch (Exception ex) {
      debugLogger.accept("读取建图时的节点失败: world=" + worldId + " msg=" + ex.getMessage());
      return Optional.empty();
    }
  }

  private void backfillBuiltNodes(
      StorageProvider provider, UUID worldId, java.util.List<RailNodeRecord> nodes) {
    if (nodes.isEmpty()) {
      return;
    }
    try {
      provider
          .transactionManager()
          .execute(
              () -> {
                provider.railSnapshotNodes().replaceWorld(worldId, nodes);
                return null;
              });
    } catch (Exception ex) {
      debugLogger.accept("补写建图时的节点失败: world=" + worldId + " msg=" + ex.getMessage());
    }
  }

  /** 载入图时读回的待重建位置，整体替换内存里的。 */
  private void restorePendingRebuild(UUID worldId, Set<PendingRebuildCell> cells) {
    synchronized (edgeOverrideLock) {
      if (cells.isEmpty()) {
        pendingRebuild.remove(worldId);
      } else {
        Set<PendingRebuildCell> copy = ConcurrentHashMap.newKeySet();
        copy.addAll(cells);
        pendingRebuild.put(worldId, copy);
      }
      edgeOverrideSnapshots.remove(worldId);
      snapshotVersion.incrementAndGet();
    }
  }

  /**
   * 从存储记录还原一张 {@link RailGraph}。
   *
   * <p>注意：该方法不会进行“签名一致性”校验；调用方需自行决定是否信任输入数据。
   */
  public static RailGraph buildGraphFromRecords(
      java.util.List<RailNodeRecord> nodeRecords, java.util.List<RailEdgeRecord> edgeRecords) {
    return buildGraphFromRecords(nodeRecords, edgeRecords, Optional.empty());
  }

  /**
   * 从纯 Node/Edge 记录与独立的稀疏联锁快照还原图。
   *
   * <p>快照缺失、Edge 签名不一致或 Zone 引用损坏时，图仍可用于诊断，但全部 Edge 会投影同一个 incomplete sentinel，运行授权保持 fail-closed。
   */
  public static RailGraph buildGraphFromRecords(
      java.util.List<RailNodeRecord> nodeRecords,
      java.util.List<RailEdgeRecord> edgeRecords,
      Optional<RailInterlockingSnapshotRecord> interlockingSnapshot) {
    Objects.requireNonNull(nodeRecords, "nodeRecords");
    Objects.requireNonNull(edgeRecords, "edgeRecords");
    Objects.requireNonNull(interlockingSnapshot, "interlockingSnapshot");
    Map<org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId, RailNode> nodesById = new HashMap<>();
    for (RailNodeRecord node : nodeRecords) {
      SignRailNode railNode =
          new SignRailNode(
              node.nodeId(),
              node.nodeType(),
              new Vector(node.x(), node.y(), node.z()),
              node.trainCartsDestination(),
              node.waypointMetadata(),
              node.doorDirection());
      nodesById.put(railNode.id(), railNode);
    }

    Map<EdgeId, RailEdge> edgesById = new HashMap<>();
    for (RailEdgeRecord edge : edgeRecords) {
      EdgeId edgeId = edge.edgeId();
      RailNode a = nodesById.get(edgeId.a());
      RailNode b = nodesById.get(edgeId.b());
      if (a == null || b == null) {
        continue;
      }
      RailEdge railEdge =
          new RailEdge(
              edgeId,
              edgeId.a(),
              edgeId.b(),
              edge.lengthBlocks(),
              edge.baseSpeedLimit(),
              edge.bidirectional(),
              Optional.of(new RailEdgeMetadata(a.waypointMetadata(), b.waypointMetadata())));
      edgesById.put(edgeId, railEdge);
    }

    // 库里带逐边足迹时，用**完整构建**那条路径重建联锁状态——只有它会建出 cell→edge 反向索引。
    //
    // 从 Zone 快照恢复（restoreInterlockingState）按设计只有 Zone、没有逐边足迹，
    // 索引必然为空、cellCoverageAvailable() 为假，于是一切以实测覆盖为放行条件的机制
    // （尾部保护释放 / Phase 4）全部 fail-closed 到一个都不放。
    //
    // 只有**当真有足迹**时才走这条；否则保持原路径，行为一字不变。
    java.util.Map<EdgeId, RailEdgeFootprint> footprintsByEdge = new HashMap<>();
    for (RailEdgeRecord record : edgeRecords) {
      if (record == null || record.edgeId() == null || record.footprintCells().isEmpty()) {
        continue;
      }
      footprintsByEdge.put(
          record.edgeId(),
          new RailEdgeFootprint(
              RailEdgeFootprint.CURRENT_FORMAT_VERSION, true, record.footprintCells()));
    }
    RailInterlockingState interlockingState =
        resolveWorldId(nodeRecords, edgeRecords)
            .map(
                worldId ->
                    footprintsByEdge.isEmpty()
                        ? restoreInterlockingState(
                            worldId, edgesById.keySet(), interlockingSnapshot)
                        : restoreFromFootprints(
                            worldId, edgesById.keySet(), footprintsByEdge, interlockingSnapshot))
            .orElseGet(RailInterlockingState::unavailable);
    Map<EdgeId, RailTrackGeometry> geometry = new HashMap<>();
    edgeRecords.forEach(
        edge -> edge.trackGeometry().ifPresent(value -> geometry.put(edge.edgeId(), value)));
    return new SimpleRailGraph(
        nodesById, edgesById, java.util.Set.of(), interlockingState, geometry);
  }

  /**
   * 带逐边足迹的还原：足迹齐全也不能自己证明完整——局部合并、刷新、局部删除会保留全部足迹但按不完整发布。完整与否以持久化快照为准，
   * 快照缺失、不匹配或记为不完整时按不完整发布（足迹仍留在索引里）。
   */
  private static RailInterlockingState restoreFromFootprints(
      UUID worldId,
      java.util.Set<EdgeId> expectedEdges,
      Map<EdgeId, RailEdgeFootprint> footprintsByEdge,
      Optional<RailInterlockingSnapshotRecord> snapshotOpt) {
    RailInterlockingState state =
        RailInterlockingState.from(worldId, expectedEdges, footprintsByEdge);
    boolean persistedComplete =
        snapshotOpt
            .filter(snapshot -> worldId.equals(snapshot.worldId()))
            .filter(
                snapshot ->
                    snapshot.formatVersion()
                        == RailInterlockingSnapshotRecord.CURRENT_FORMAT_VERSION)
            .filter(
                snapshot ->
                    RailInterlockingEdgeSignature.of(expectedEdges)
                        .equals(snapshot.edgeSignature()))
            .map(snapshot -> snapshot.coverage().complete())
            .orElse(false);
    return persistedComplete ? state : state.withCoverageMarkedIncomplete();
  }

  private static RailInterlockingState restoreInterlockingState(
      UUID worldId,
      java.util.Set<EdgeId> expectedEdges,
      Optional<RailInterlockingSnapshotRecord> snapshotOpt) {
    if (snapshotOpt.isEmpty()) {
      return RailInterlockingState.incomplete(worldId, expectedEdges);
    }
    RailInterlockingSnapshotRecord snapshot = snapshotOpt.get();
    String currentSignature = RailInterlockingEdgeSignature.of(expectedEdges);
    if (!worldId.equals(snapshot.worldId())
        || snapshot.formatVersion() != RailInterlockingSnapshotRecord.CURRENT_FORMAT_VERSION
        || !currentSignature.equals(snapshot.edgeSignature())) {
      return RailInterlockingState.incomplete(worldId, expectedEdges);
    }
    try {
      return RailInterlockingState.fromSnapshot(
          worldId, expectedEdges, snapshot.coverage(), snapshot.zones());
    } catch (IllegalArgumentException exception) {
      return RailInterlockingState.incomplete(worldId, expectedEdges);
    }
  }

  private static Optional<UUID> resolveWorldId(
      java.util.List<RailNodeRecord> nodeRecords, java.util.List<RailEdgeRecord> edgeRecords) {
    if (!edgeRecords.isEmpty()) {
      return Optional.of(edgeRecords.get(0).worldId());
    }
    if (!nodeRecords.isEmpty()) {
      return Optional.of(nodeRecords.get(0).worldId());
    }
    return Optional.empty();
  }

  public record RailGraphSnapshot(RailGraph graph, Instant builtAt) {
    public RailGraphSnapshot {
      Objects.requireNonNull(graph, "graph");
      Objects.requireNonNull(builtAt, "builtAt");
    }
  }

  /** 仅当原图与联锁状态仍是准备时的对象才可复用。空范围表示两图投影完全相同。 */
  private record PreparedProjection(
      RailGraphSnapshot previous, RailInterlockingState state, Optional<GraphSwitchScope> scope) {}

  /** {@link #prepareSnapshot} 的结果：派生索引已建好的新图，跨世界开启时附带路网候选。交给带它的切换入口。 */
  public static final class PreparedSnapshot {

    private final RailGraph graph;
    private final Optional<PreparedProjection> projection;
    private final Map<EdgeId, List<EdgeId>> subEdges;
    private final RailNetworkCache.Prebuilt network;
    private final Map<EdgeId, RailEdgeOverrideRecord> overrides;
    private final org.fetarute.fetaruteTCAddon.dispatcher.graph.portal.PortalLinkRegistry links;

    private PreparedSnapshot(
        RailGraph graph,
        Optional<PreparedProjection> projection,
        RailNetworkCache.Prebuilt network,
        org.fetarute.fetaruteTCAddon.dispatcher.graph.portal.PortalLinkRegistry links,
        Map<EdgeId, RailEdgeOverrideRecord> overrides) {
      this.overrides = Map.copyOf(overrides);
      this.graph = graph;
      this.projection = projection;
      this.subEdges = subEdgesOf(graph);
      this.network = network;
      this.links = links;
    }

    /** 将要切换上去的图。 */
    public RailGraph graph() {
      return graph;
    }

    /** 附带的路网候选；跨世界未开启或没有传送门连接时为 {@code null}。只供测试核对切换时是否原样换上。 */
    org.fetarute.fetaruteTCAddon.dispatcher.graph.network.RailNetwork network() {
      return network == null ? null : network.network();
    }
  }

  /**
   * 快照已失效：节点集合（签名）与当前 rail_nodes 不一致，旧图应提示重建。
   *
   * @param snapshotRetained 旧图是否继续在用（变化的节点没有交路在用时保留）
   */
  public record RailGraphStaleState(
      Instant builtAt,
      String snapshotSignature,
      String currentSignature,
      int snapshotNodeCount,
      int snapshotEdgeCount,
      int currentNodeCount,
      boolean snapshotRetained) {
    public RailGraphStaleState {
      Objects.requireNonNull(builtAt, "builtAt");
      snapshotSignature = snapshotSignature == null ? "" : snapshotSignature;
      currentSignature = currentSignature == null ? "" : currentSignature;
    }

    /** 旧图已移出内存的失效状态。 */
    public RailGraphStaleState(
        Instant builtAt,
        String snapshotSignature,
        String currentSignature,
        int snapshotNodeCount,
        int snapshotEdgeCount,
        int currentNodeCount) {
      this(
          builtAt,
          snapshotSignature,
          currentSignature,
          snapshotNodeCount,
          snapshotEdgeCount,
          currentNodeCount,
          false);
    }

    RailGraphStaleState withSnapshotRetained(boolean retained) {
      return retained == snapshotRetained
          ? this
          : new RailGraphStaleState(
              builtAt,
              snapshotSignature,
              currentSignature,
              snapshotNodeCount,
              snapshotEdgeCount,
              currentNodeCount,
              retained);
    }
  }
}
