package org.fetarute.fetaruteTCAddon.dispatcher.graph.persist;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.stream.JsonReader;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.PendingRebuildCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphInterlockingSupport;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.TrackSourceStamp;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphBuildResult;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphSignature;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry.RailTrackGeometryCodec;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingEdgeSignature;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointKind;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointMetadata;

/**
 * 未激活调度图的本地缓存，与生效中的 SQL 快照隔离。
 *
 * <p>格式 v2 起写盘；v3 加逐边足迹与开头的计数；v4 加原始来源会话与 epoch；v5 加几何凭据；v6 加本次重扫已核准的待重建记录。v2、v3
 * 只能查看摘要，缺少来源凭据时必须重建。 节点的开门方向是可选栏；缺失时读回为空。
 *
 * <p>线程：{@link #save} 可在后台线程调用；落盘那一步与 {@link #delete} 互斥，{@code stillWanted} 在同一把锁里判定，
 * 被取代的保存不会在清理之后再写出文件。
 */
public final class PendingRailGraphStore {
  private static final int FORMAT_VERSION = 6;
  private static final int OLDEST_READABLE_VERSION = 2;
  private static final Gson GSON = new Gson();

  /** 写在文件开头的元数据，顺序固定，状态显示读到计数即止。 */
  private static final List<String> HEADER_FIELDS =
      List.of("version", "world", "builtAt", "nodeCount", "edgeCount");

  private final Path directory;

  public PendingRailGraphStore(Path directory) {
    this.directory = Objects.requireNonNull(directory, "directory");
  }

  /**
   * 候选及其合并基线；基线变化后必须重新构建，不能覆盖后来更新的图。
   *
   * @param reviewed 本次探索通过解封检查的记录。合并图还含旁线旧足迹，不能用整张候选图充当探索图。
   */
  public record Candidate(
      RailGraphBuildResult result,
      Optional<Instant> baseBuiltAt,
      String baseNodeSignature,
      Optional<TrackSourceStamp> sourceStamp,
      Set<PendingRebuildCell> reviewed) {
    /** 没有重扫凭据的候选只能清理已离图的位置。 */
    public Candidate(
        RailGraphBuildResult result,
        Optional<Instant> baseBuiltAt,
        String baseNodeSignature,
        Optional<TrackSourceStamp> sourceStamp) {
      this(result, baseBuiltAt, baseNodeSignature, sourceStamp, Set.of());
    }

    /** 旧格式没有来源凭据，只能用于显示摘要，激活时必须要求重建。 */
    public Candidate(
        RailGraphBuildResult result, Optional<Instant> baseBuiltAt, String baseNodeSignature) {
      this(result, baseBuiltAt, baseNodeSignature, Optional.empty());
    }

    public Candidate {
      Objects.requireNonNull(result, "result");
      Objects.requireNonNull(baseBuiltAt, "baseBuiltAt");
      Objects.requireNonNull(baseNodeSignature, "baseNodeSignature");
      Objects.requireNonNull(sourceStamp, "sourceStamp");
      reviewed = Set.copyOf(reviewed);
    }

    /**
     * 来源和合并基线核对通过后，按激活时的封锁重新生成写入清单。离图位置仍走通用检查。 {@link PendingRebuildCell#equals}
     * 只比较位置和原因，还须比对首次记录时间，避免解除同位置后来重新登记的封锁。
     */
    public Set<PendingRebuildCell> planReleases(Set<PendingRebuildCell> pending) {
      var offGraph = RailGraphService.planReleases(result.graph(), Optional.empty(), pending);
      if (reviewed.isEmpty() || pending.isEmpty()) {
        return offGraph;
      }
      var times =
          reviewed.stream()
              .collect(Collectors.toMap(entry -> entry, PendingRebuildCell::firstSeen));
      var released = new HashSet<>(offGraph);
      for (var entry : pending) {
        if (entry.firstSeen().equals(times.get(entry))) {
          released.add(entry);
        }
      }
      return Set.copyOf(released);
    }

    /** 按 SQL 的毫秒精度校验生效图版本，并确认等待期间节点注册表未变化。 */
    public boolean matchesBase(Optional<Instant> builtAt, String nodeSignature) {
      return baseBuiltAt.map(Instant::toEpochMilli).equals(builtAt.map(Instant::toEpochMilli))
          && baseNodeSignature.equals(nodeSignature);
    }
  }

  /**
   * 状态显示用的候选摘要。
   *
   * @param nodeCount 节点数
   * @param edgeCount 区间数
   * @param builtAt 候选的构建时间
   */
  public record Summary(int nodeCount, int edgeCount, Instant builtAt) {
    public Summary {
      Objects.requireNonNull(builtAt, "builtAt");
    }
  }

  /** 原子替换该世界的候选，见 {@link #save(UUID, Candidate, BooleanSupplier)}。 */
  public void save(UUID worldId, Candidate candidate) throws IOException {
    save(worldId, candidate, () -> true);
  }

  /**
   * 原子替换该世界的候选：拓扑、Zone 局部证据与逐边足迹。
   *
   * <p>逐边足迹必须带上：激活时整份写库（rail_edges 按世界整表替换），候选没有足迹就会把库里的足迹清空， 覆盖索引从此不可用，尾部保护与 Phase 4 保守到下一次
   * build。覆盖不可用的候选不写足迹（没有可写的），读回后照旧保守。
   *
   * <p>序列化与写临时文件不持锁；落盘前在锁内再问一次 {@code stillWanted}，为假时丢弃临时文件。
   *
   * @param stillWanted 这份候选是否仍是该世界最新要保存的（没被更新的保存或清理取代）
   * @return 是否已落盘
   */
  public boolean save(UUID worldId, Candidate candidate, BooleanSupplier stillWanted)
      throws IOException {
    var result = candidate.result();
    if (!(result.graph() instanceof RailGraphInterlockingSupport support)
        || !support.interlockingState().available()) {
      throw new IOException("候选图缺少稀疏联锁状态");
    }
    var state = support.interlockingState();
    var footprints =
        state.cellCoverageAvailable()
            ? state.footprintCellsByEdge()
            : java.util.Map.<EdgeId, java.util.Set<RailFootprintCell>>of();
    var snapshot =
        new RailInterlockingSnapshotRecord(
            worldId,
            RailInterlockingSnapshotRecord.CURRENT_FORMAT_VERSION,
            RailInterlockingEdgeSignature.of(state.expectedEdges()),
            state.coverage(),
            state.exactZones());
    var nodes = result.nodes().stream().map(NodeData::from).toList();
    var edges =
        result.graph().edges().stream()
            .map(
                edge ->
                    new EdgeData(
                        edge.id().a().value(),
                        edge.id().b().value(),
                        edge.lengthBlocks(),
                        edge.baseSpeedLimit(),
                        edge.bidirectional(),
                        RailEdgeFootprintCodec.encode(
                            footprints.getOrDefault(edge.id(), java.util.Set.of())),
                        RailTrackGeometryCodec.encode(
                            Optional.ofNullable(result.graph().trackGeometry().get(edge.id())))))
            .toList();
    var data =
        new Data(
            FORMAT_VERSION,
            worldId.toString(),
            result.builtAt().toString(),
            nodes.size(),
            edges.size(),
            result.nodeSignature(),
            candidate.baseBuiltAt().map(Instant::toString).orElse(null),
            candidate.baseNodeSignature(),
            candidate.sourceStamp().map(stamp -> stamp.sessionId().toString()).orElse(null),
            candidate.sourceStamp().map(TrackSourceStamp::epoch).orElse(null),
            nodes,
            edges,
            RailInterlockingSnapshotCodec.encode(snapshot),
            candidate.reviewed().stream()
                .filter(entry -> !state.edgesForCell(entry.cell()).isEmpty())
                .map(entry -> RebuildData.from(entry, state.edgesForCell(entry.cell())))
                .toList());
    Files.createDirectories(directory);
    Path temp = Files.createTempFile(directory, "candidate-", ".tmp");
    try {
      Files.writeString(temp, GSON.toJson(headerFirst(GSON.toJsonTree(data).getAsJsonObject())));
      synchronized (this) {
        if (!stillWanted.getAsBoolean()) {
          return false;
        }
        try {
          Files.move(
              temp,
              file(worldId),
              StandardCopyOption.ATOMIC_MOVE,
              StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
          Files.move(temp, file(worldId), StandardCopyOption.REPLACE_EXISTING);
        }
        return true;
      }
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  private static JsonObject headerFirst(JsonObject json) {
    JsonObject ordered = new JsonObject();
    for (String field : HEADER_FIELDS) {
      ordered.add(field, json.get(field));
    }
    json.entrySet().stream()
        .filter(entry -> !HEADER_FIELDS.contains(entry.getKey()))
        .forEach(entry -> ordered.add(entry.getKey(), entry.getValue()));
    return ordered;
  }

  /**
   * 读候选的节点数、区间数与构建时间，供 {@code /fta graph status} 显示。
   *
   * <p>只流式读取文件开头的元数据，不解码拓扑与联锁、不建图；旧缓存没有计数时退回读整份候选（{@link #load}）。
   *
   * @throws IOException 文件读不了、格式或世界不匹配
   */
  public Optional<Summary> summary(UUID worldId) throws IOException {
    Path file = file(worldId);
    if (!Files.exists(file)) {
      return Optional.empty();
    }
    Map<String, String> header = new HashMap<>();
    try (JsonReader reader = new JsonReader(Files.newBufferedReader(file))) {
      reader.beginObject();
      while (reader.hasNext() && header.size() < HEADER_FIELDS.size()) {
        String name = reader.nextName();
        if (!HEADER_FIELDS.contains(name)) {
          // 计数写在拓扑之前：先遇到别的字段就是没有计数的旧缓存。
          break;
        }
        header.put(name, reader.nextString());
      }
    } catch (RuntimeException ex) {
      throw new IOException("候选图缓存损坏: " + file, ex);
    }
    if (header.size() == HEADER_FIELDS.size()) {
      try {
        checkVersionAndWorld(Integer.parseInt(header.get("version")), header.get("world"), worldId);
        return Optional.of(
            new Summary(
                Integer.parseInt(header.get("nodeCount")),
                Integer.parseInt(header.get("edgeCount")),
                Instant.parse(header.get("builtAt"))));
      } catch (RuntimeException ex) {
        throw new IOException("候选图缓存损坏: " + file, ex);
      }
    }
    return load(worldId)
        .map(
            candidate ->
                new Summary(
                    candidate.result().graph().nodes().size(),
                    candidate.result().graph().edges().size(),
                    candidate.result().builtAt()));
  }

  private static void checkVersionAndWorld(int version, String world, UUID worldId) {
    if (version < OLDEST_READABLE_VERSION
        || version > FORMAT_VERSION
        || !worldId.toString().equals(world)) {
      throw new IllegalArgumentException("候选图格式或世界不匹配");
    }
  }

  /** 重载候选拓扑、稀疏联锁与逐边足迹；v2 缓存没有足迹，读回后覆盖索引不可用。损坏记录拒绝激活。 */
  public Optional<Candidate> load(UUID worldId) throws IOException {
    Path file = file(worldId);
    if (!Files.exists(file)) {
      return Optional.empty();
    }
    try {
      Data data = GSON.fromJson(Files.readString(file), Data.class);
      checkVersionAndWorld(data.version(), data.world(), worldId);
      List<RailNodeRecord> nodes = data.nodes().stream().map(node -> node.record(worldId)).toList();
      List<RailEdgeRecord> edges = data.edges().stream().map(edge -> edge.record(worldId)).toList();
      if (!data.signature().equals(RailGraphSignature.signatureForNodes(nodes))) {
        throw new IllegalArgumentException("候选图节点签名不匹配");
      }
      var state = RailInterlockingSnapshotCodec.decode(worldId, data.interlocking()).orElseThrow();
      var expectedEdges = edges.stream().map(RailEdgeRecord::edgeId).collect(Collectors.toSet());
      if (state.formatVersion() != RailInterlockingSnapshotRecord.CURRENT_FORMAT_VERSION
          || !state.edgeSignature().equals(RailInterlockingEdgeSignature.of(expectedEdges))) {
        throw new IllegalArgumentException("候选图联锁格式或 Edge 签名不匹配");
      }
      var graph = RailGraphService.buildGraphFromRecords(nodes, edges, Optional.of(state));
      if (graph.nodes().size() != nodes.size() || graph.edges().size() != edges.size()) {
        throw new IllegalArgumentException("候选图端点缺失或记录重复");
      }
      // 普通图加载器将损坏的 Zone 引用或覆盖计数降为 sentinel；候选不能发布这种降级结果。
      var restoredState = ((RailGraphInterlockingSupport) graph).interlockingState();
      if (!restoredState.coverage().equals(state.coverage())
          || !restoredState.exactZones().equals(state.zones())) {
        throw new IllegalArgumentException("候选图联锁证据损坏");
      }
      var result =
          new RailGraphBuildResult(
              graph, Instant.parse(data.builtAt()), data.signature(), nodes, List.of(), List.of());
      return Optional.of(
          new Candidate(
              result,
              Optional.ofNullable(data.baseBuiltAt()).map(Instant::parse),
              data.baseNodeSignature(),
              sourceStamp(data),
              data.version() < 6
                  ? Set.of()
                  : data.reviewed().stream()
                      .map(row -> row.restore(restoredState.edgesForCell(row.cell())))
                      .collect(Collectors.toUnmodifiableSet())));
    } catch (RuntimeException ex) {
      throw new IOException("候选图缓存损坏: " + file, ex);
    }
  }

  /** 旧格式不推断来源；v4 的不完整凭据视为损坏，不能拿当前会话替代。 */
  private static Optional<TrackSourceStamp> sourceStamp(Data data) {
    if (data.version() < 4 || (data.sourceSession() == null && data.sourceEpoch() == null)) {
      return Optional.empty();
    }
    if (data.sourceSession() == null || data.sourceEpoch() == null) {
      throw new IllegalArgumentException("候选图来源凭据不完整");
    }
    return Optional.of(
        new TrackSourceStamp(UUID.fromString(data.sourceSession()), data.sourceEpoch()));
  }

  /** 激活或明确删除生效图后清除候选，避免将旧结果重新发布。 */
  public synchronized void delete(UUID worldId) throws IOException {
    Files.deleteIfExists(file(worldId));
  }

  private Path file(UUID worldId) {
    return directory.resolve(Objects.requireNonNull(worldId, "worldId") + ".json");
  }

  /**
   * @param nodeCount 节点数；v2 没有这一栏
   * @param edgeCount 区间数；v2 没有这一栏
   */
  private record Data(
      int version,
      String world,
      String builtAt,
      Integer nodeCount,
      Integer edgeCount,
      String signature,
      String baseBuiltAt,
      String baseNodeSignature,
      String sourceSession,
      Long sourceEpoch,
      List<NodeData> nodes,
      List<EdgeData> edges,
      String interlocking,
      List<RebuildData> reviewed) {}

  /** 只保存原建图已逐方块核过全部共用边和关联牌子的记录。离图位置不存，激活时重新判断。 原因和首次记录时间用空串显式表示缺失，字段损坏时不能把牌子封锁读成改轨封锁。 */
  private record RebuildData(
      RailFootprintCell cell, String cause, String firstSeen, Set<EdgeId> edges) {
    static RebuildData from(PendingRebuildCell entry, Set<EdgeId> edges) {
      return new RebuildData(
          entry.cell(),
          entry.cause().map(NodeId::value).orElse(""),
          entry.firstSeen().map(Instant::toString).orElse(""),
          edges);
    }

    PendingRebuildCell restore(Set<EdgeId> retained) {
      if (retained.isEmpty() || !retained.equals(edges)) {
        throw new IllegalArgumentException("候选图重扫记录与区间足迹不符");
      }
      return new PendingRebuildCell(
          cell,
          cause.isEmpty() ? Optional.empty() : Optional.of(NodeId.of(cause)),
          firstSeen.isEmpty() ? Optional.empty() : Optional.of(Instant.parse(firstSeen)));
    }
  }

  /**
   * @param door 开门方向（{@link RailNodeRecord#doorDirection()}）；没有开门方向时不写出，旧缓存没有这一栏，读回为空
   */
  private record NodeData(
      String id,
      NodeType type,
      int x,
      int y,
      int z,
      String destination,
      WaypointData waypoint,
      String door) {
    static NodeData from(RailNodeRecord node) {
      return new NodeData(
          node.nodeId().value(),
          node.nodeType(),
          node.x(),
          node.y(),
          node.z(),
          node.trainCartsDestination().orElse(null),
          node.waypointMetadata().map(WaypointData::from).orElse(null),
          node.doorDirection().orElse(null));
    }

    RailNodeRecord record(UUID world) {
      return new RailNodeRecord(
          world,
          NodeId.of(id),
          type,
          x,
          y,
          z,
          Optional.ofNullable(destination),
          Optional.ofNullable(waypoint).map(WaypointData::metadata),
          Optional.ofNullable(door));
    }
  }

  private record WaypointData(
      String operator,
      String origin,
      String destination,
      int track,
      String sequence,
      WaypointKind kind) {
    static WaypointData from(WaypointMetadata metadata) {
      return new WaypointData(
          metadata.operator(),
          metadata.originStation(),
          metadata.destinationStation().orElse(null),
          metadata.trackNumber(),
          metadata.sequence().orElse(null),
          metadata.kind());
    }

    WaypointMetadata metadata() {
      return new WaypointMetadata(
          operator,
          origin,
          Optional.ofNullable(destination),
          track,
          Optional.ofNullable(sequence),
          kind);
    }
  }

  /**
   * @param geometry v5 起保存的版本化几何凭据；旧缓存没有凭据，仍可诊断但不能跳过几何认证
   * @param footprint 逐边足迹（{@link RailEdgeFootprintCodec} 写法）；v2 缓存没有这一栏，读回为空
   */
  private record EdgeData(
      String a,
      String b,
      int length,
      double speed,
      boolean bidirectional,
      String footprint,
      String geometry) {
    RailEdgeRecord record(UUID world) {
      return new RailEdgeRecord(
          world,
          EdgeId.undirected(NodeId.of(a), NodeId.of(b)),
          length,
          speed,
          bidirectional,
          RailEdgeFootprintCodec.decode(footprint),
          RailTrackGeometryCodec.decode(geometry));
    }
  }
}
