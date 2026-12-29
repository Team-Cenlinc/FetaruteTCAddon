package org.fetarute.fetaruteTCAddon.command;

import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphLocalEdit;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.TrackSourceStamp;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphBuildResult;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphSignature;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeOverrideRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailGraphSnapshotRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache.RouteEntry;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteNodeUsage;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/** 一次局部操作的预览。绑定发起时的世界、图、牌子、轨道来源和运维配置，确认时使用同一候选。 候选只在内存中短期保留，不能由普通的 graph activate 绕过局部操作的各项复核。 */
record LocalGraphPreview(
    UUID token,
    Baseline baseline,
    RailGraphLocalEdit edit,
    RailGraphBuildResult result,
    RailGraphService.PreparedSnapshot prepared,
    Set<OccupancyResource> resources,
    GraphDelta delta,
    Set<NodeId> registryScope,
    List<RailNodeRecord> registryNodes,
    Set<EdgeId> captured,
    String removedNames,
    String beforeEdges,
    String afterEdges,
    Instant expiresAt) {

  /** 主线程在开始探索前捕获版本和引用。交路清单及数据库行在后台读取。 */
  record Inputs(
      UUID world,
      RailGraph graph,
      Instant builtAt,
      TrackSourceStamp source,
      long version,
      RouteDefinitionCache routes,
      long routeRevision) {}

  /** 持久化快照和现行牌子分别核对，避免把未入图的改牌当成已经建好的节点。 */
  record Baseline(
      Inputs inputs,
      RailGraphSnapshotRecord snapshot,
      Set<RailNodeRecord> stored,
      long currentRevision,
      long snapshotRevision,
      Set<String> cautions,
      Set<EdgeId> overrides) {
    Baseline {
      stored = Set.copyOf(stored);
      cautions = Set.copyOf(cautions);
      overrides = Set.copyOf(overrides);
    }

    static Baseline read(Inputs inputs, StorageProvider provider, RailGraphService service) {
      var id = inputs.world();
      long currentRevision = provider.railNodes().revision(id);
      long snapshotRevision = provider.railSnapshotNodes().revision(id);
      var snapshot =
          provider
              .railGraphSnapshots()
              .findByWorld(id)
              .orElseThrow(() -> new IllegalStateException("缺少已保存的建图快照，请先完整建图"));
      var original = provider.railSnapshotNodes().listByWorld(id);
      if (!matchesBuildTime(snapshot.builtAt(), inputs.builtAt())
          || snapshot.nodeCount() != original.size()
          || snapshot.edgeCount() != inputs.graph().edges().size()
          || !snapshot.nodeSignature().equals(RailGraphSignature.signatureForNodes(original))
          || !Set.copyOf(original)
              .equals(Set.copyOf(FtaGraphCommand.nodeRecordsFromGraph(id, inputs.graph())))) {
        throw new IllegalStateException("存储中的建图快照与生效图不符，请先核对原图");
      }
      return new Baseline(
          inputs,
          snapshot,
          Set.copyOf(provider.railNodes().listByWorld(id)),
          currentRevision,
          snapshotRevision,
          service.componentCautions(id).keySet(),
          readOverrides(provider, id));
    }

    /** SQLite 保存毫秒，已有 MySQL 表的 TIMESTAMP 列只保存整秒，写入时可能向上取整。 */
    private static boolean matchesBuildTime(Instant stored, Instant live) {
      return stored.toEpochMilli() == live.toEpochMilli()
          || (stored.getNano() == 0
              && (stored.getEpochSecond() == live.getEpochSecond()
                  || (live.getNano() >= 500_000_000
                      && stored.getEpochSecond() == live.getEpochSecond() + 1)));
    }

    /** 节点表和运维覆盖表只在后台重新读取。事务内再检查两个仓库的写入版本。 */
    void verifyStorage(StorageProvider provider) {
      var world = inputs.world();
      var rows = provider.railNodes().listByWorld(world);
      if (rows.size() != stored.size()
          || !stored.containsAll(rows)
          || !overrides.equals(readOverrides(provider, world))) {
        throw new IllegalStateException("预览后节点表或区间覆盖已变化");
      }
      verifyRevisions(provider);
    }

    void verifyRevisions(StorageProvider provider) {
      if (provider.railNodes().revision(inputs.world()) != currentRevision
          || provider.railSnapshotNodes().revision(inputs.world()) != snapshotRevision) {
        throw new IllegalStateException("预览后节点表已变化");
      }
    }

    private static Set<EdgeId> readOverrides(StorageProvider provider, UUID world) {
      return provider.railEdgeOverrides().listByWorld(world).stream()
          .map(RailEdgeOverrideRecord::edgeId)
          .collect(Collectors.toUnmodifiableSet());
    }
  }

  /** 后台核对未改动的线路、筛选交路并准备差异和派生索引。 */
  static LocalGraphPreview create(
      Baseline baseline, RailGraphLocalEdit edit, RailGraphService service) {
    UUID world = baseline.inputs().world();
    if (baseline.inputs().graph() != edit.original()) {
      throw new IllegalArgumentException("预览基线已变化");
    }
    Set<OccupancyResource> resources =
        edit.validate(baseline.cautions(), baseline.overrides()::contains);
    var released = edit.validatePending(service.pendingRebuildCells(world));
    validateRoutes(edit, baseline.inputs().routes().entries());
    List<RailNodeRecord> nodes = FtaGraphCommand.nodeRecordsFromGraph(world, edit.graph());
    var old = Set.copyOf(FtaGraphCommand.nodeRecordsFromGraph(world, edit.original()));
    verifyStored(baseline, edit, nodes, old);
    var scope = edit.registryScope();
    var scanned =
        edit.explored()
            .map(graph -> graph.edges().stream().map(edge -> edge.id()).collect(Collectors.toSet()))
            .orElse(Set.of());
    var delta = GraphDelta.prepare(baseline, edit, nodes, old, released);
    var result =
        new RailGraphBuildResult(
            edit.graph(),
            delta
                .metadata()
                .map(RailGraphSnapshotRecord::builtAt)
                .orElse(baseline.inputs().builtAt()),
            delta.metadata().orElse(baseline.snapshot()).nodeSignature(),
            nodes,
            List.of(),
            List.of());
    return new LocalGraphPreview(
        UUID.randomUUID(),
        baseline,
        edit,
        result,
        service.prepareSnapshot(world, edit.graph()),
        resources,
        delta,
        scope,
        registryNodes(nodes, scope),
        edit.explored()
            .map(walked -> FtaGraphCommand.freshlyCaptured(walked, edit.graph()))
            .orElse(Set.of()),
        edit.removed().stream()
            .sorted()
            .map(NodeId::value)
            .collect(Collectors.joining(", ", "[", "]")),
        describeEdges(edit.original(), edit.oldEdges()),
        describeEdges(edit.graph(), scanned),
        Instant.now().plusSeconds(120));
  }

  /** 未入图的其他改牌也要保护。范围内的存储行只能对应旧牌或本轮实测牌，异地同号不能覆盖。 */
  private static void verifyStored(
      Baseline baseline,
      RailGraphLocalEdit edit,
      List<RailNodeRecord> nodes,
      Set<RailNodeRecord> old) {
    Set<NodeId> scope = edit.scope();
    var next = Set.copyOf(nodes);
    for (RailNodeRecord row : baseline.stored()) {
      if (!next.contains(row) && !(scope.contains(row.nodeId()) && old.contains(row))) {
        throw new IllegalArgumentException("节点表有范围外或未核实的改动 " + row.nodeId());
      }
    }
    for (RailNodeRecord row : nodes) {
      if (!scope.contains(row.nodeId()) && !baseline.stored().contains(row)) {
        throw new IllegalArgumentException("范围外的牌子已修改或移除 " + row.nodeId());
      }
    }
  }

  /** 交路声明含动态站台、出入库与车库池。单删还不能切断途经的区间，其他运营商的既有路径也不能改变。 */
  static void validateRoutes(RailGraphLocalEdit edit, Collection<RouteEntry> routes) {
    if (routes.isEmpty()) {
      return;
    }
    var removed = edit.removed();
    if (!removed.isEmpty()) {
      var usage = RouteNodeUsage.index(routes);
      for (NodeId id : removed) {
        usage
            .findUse(id)
            .ifPresent(
                use -> {
                  throw new IllegalArgumentException(id + " 仍被引用，" + use);
                });
      }
    }
    LocalRouteImpact.validate(edit, routes);
  }

  /** 命令确认绑定的是预览编号及其输入，任何变化都须重新预览。 */
  void verify(String confirmation, Inputs current, Instant now) {
    if (!token.toString().equals(confirmation)
        || !now.isBefore(expiresAt)
        || !baseline.inputs().equals(current)) {
      throw new IllegalStateException("预览已过期，或运行图、牌子、交路、限速、轨道已变化，请重新预览");
    }
  }

  /** 不按位置清空登记。若操作会覆盖范围外的新牌或移走异地同号登记，则拒绝发布。 */
  void verifyRegistry(SignNodeRegistry registry) {
    Map<NodeId, Set<RailBlockPos>> positions = new java.util.HashMap<>();
    Set<NodeId> scope = registryScope;
    for (var graph : List.of(edit.original(), edit.graph())) {
      for (NodeId id : scope) {
        graph
            .findNode(id)
            .ifPresent(
                node -> {
                  var pos = node.worldPosition();
                  positions
                      .computeIfAbsent(id, ignored -> new HashSet<>())
                      .add(new RailBlockPos(pos.getBlockX(), pos.getBlockY(), pos.getBlockZ()));
                });
      }
    }
    Set<RailBlockPos> all = new HashSet<>();
    for (var row : registryNodes()) {
      all.add(new RailBlockPos(row.x(), row.y(), row.z()));
    }
    for (var info : registry.snapshotInfos().values()) {
      if (!baseline.inputs().world().equals(info.worldId())) {
        continue;
      }
      NodeId id = info.definition().nodeId();
      var pos = new RailBlockPos(info.x(), info.y(), info.z());
      if ((all.contains(pos) || scope.contains(id))
          && !positions.getOrDefault(id, Set.of()).contains(pos)) {
        throw new IllegalStateException("存在范围外同格或异地同名登记 " + id);
      }
    }
  }

  /** 只向注册表重放本段手写牌子，单删后也保留同格已经更正的牌子。 */
  private static List<RailNodeRecord> registryNodes(List<RailNodeRecord> nodes, Set<NodeId> ids) {
    return nodes.stream()
        .filter(row -> ids.contains(row.nodeId()))
        .filter(
            row ->
                switch (row.nodeType()) {
                  case STATION, DEPOT, WAYPOINT -> true;
                  default -> false;
                })
        .toList();
  }

  /** 按端点列出每条边的变化，长度以格计，不省略同名但重新测量的边。 */
  private static String describeEdges(RailGraph graph, Set<EdgeId> ids) {
    return ids.stream()
        .sorted()
        .map(
            id ->
                id.a()
                    + " ↔ "
                    + id.b()
                    + " ("
                    + graph.findEdge(id).orElseThrow().lengthBlocks()
                    + ")")
        .collect(Collectors.joining("，"));
  }
}
