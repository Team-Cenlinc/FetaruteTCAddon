package org.fetarute.fetaruteTCAddon.command;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.PendingRebuildCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphInterlockingSupport;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphLocalEdit;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphBuildResult;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphSignature;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailGraphSnapshotRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailInterlockingSnapshotRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailNodeRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/** 完整建图和局部维护共用的差异写入清单。建牌、拆牌会提前更新现行表，故两份节点表各自和实际旧行比较。 保留边即使编号没变，也要比较长度、速度、方向、足迹和几何凭据。 */
record GraphDelta(
    Stored before,
    Nodes current,
    Nodes snapshot,
    Set<PendingRebuildCell> released,
    Set<EdgeId> removed,
    List<RailEdgeRecord.Encoded> changed,
    Optional<RailInterlockingSnapshotRecord.Encoded> interlocking,
    Optional<RailGraphSnapshotRecord> metadata,
    boolean clearSnapshot) {

  /** 写入前的实际行。完整建图从存储读取，用于旧图合并、按键比较和撤销。局部预览只收集本段需要还原的边。 节点表与建图节点表分别记录版本，不能拿前者当作后者的回滚依据。 */
  record Stored(
      UUID world,
      long currentRevision,
      long snapshotRevision,
      Optional<RailGraphSnapshotRecord> metadata,
      Set<RailNodeRecord> signs,
      Set<RailNodeRecord> nodes,
      Map<EdgeId, RailEdgeRecord> edges,
      Optional<RailInterlockingSnapshotRecord> locking) {

    static Stored read(StorageProvider provider, UUID world) {
      var signs = provider.railNodes();
      var nodes = provider.railSnapshotNodes();
      return new Stored(
          world,
          signs.revision(world),
          nodes.revision(world),
          provider.railGraphSnapshots().findByWorld(world),
          Set.copyOf(signs.listByWorld(world)),
          Set.copyOf(nodes.listByWorld(world)),
          provider.railEdges().listByWorld(world).stream()
              .collect(Collectors.toUnmodifiableMap(RailEdgeRecord::edgeId, row -> row)),
          provider.railInterlockingSnapshots().findByWorld(world));
    }

    /** 内存图移出后按建图时的节点还原，避免拿拆牌后的现行表截断其他线路。旧库缺建图节点才用现行表。 */
    Optional<RailGraph> graph() {
      var rows = nodes.isEmpty() ? signs : nodes;
      if (rows.isEmpty() && edges.isEmpty()) {
        return Optional.empty();
      }
      var restored =
          RailGraphService.buildGraphFromRecords(
              List.copyOf(rows), List.copyOf(edges.values()), locking);
      checkCoverage(restored);
      return Optional.of(restored);
    }

    /** 合并基线不能漏掉库里已有的分量。特别是缺端点的边，反序列化时会被忽略，不能再当作本次删除。 */
    void checkCoverage(RailGraph base) {
      if (nodes.stream().anyMatch(row -> base.findNode(row.nodeId()).isEmpty())
          || edges.keySet().stream().anyMatch(id -> base.findEdge(id).isEmpty())) {
        throw new IllegalStateException("存储中存在生效图未覆盖的节点或区间，请先核对快照");
      }
    }

    void verify(StorageProvider provider) {
      if (!provider.railGraphSnapshots().findByWorld(world).equals(metadata)
          || provider.railNodes().revision(world) != currentRevision
          || provider.railSnapshotNodes().revision(world) != snapshotRevision) {
        throw new IllegalStateException("写入前建图快照或节点表已变化，请重新构建");
      }
    }
  }

  /** 对比实际旧行。沿用区间不参与写入，即使它与重测区间在同一个连通分量里。 */
  static GraphDelta full(
      Stored old, RailGraphBuildResult result, Set<PendingRebuildCell> released) {
    var world = old.world();
    RailGraph graph = result.graph();
    var nodes = result.nodes();
    if (nodes.stream().anyMatch(n -> !n.worldId().equals(world))) {
      throw new IllegalArgumentException("节点不属于本次建图的世界");
    }
    var retained = nodes.stream().map(RailNodeRecord::nodeId).collect(Collectors.toSet());
    var dropped = new HashSet<NodeId>();
    for (var row : old.nodes()) {
      if (!retained.contains(row.nodeId())) {
        dropped.add(row.nodeId());
      }
    }
    for (var row : old.signs()) {
      if (!retained.contains(row.nodeId())) {
        dropped.add(row.nodeId());
      }
    }
    var removed = new HashSet<>(old.edges().keySet());
    var changed = new ArrayList<RailEdgeRecord.Encoded>();
    for (var edge : graph.edges()) {
      removed.remove(edge.id());
      var next = RailEdgeRecord.fromGraph(world, graph, edge);
      if (!next.equals(old.edges().get(edge.id()))) {
        changed.add(next.encode());
      }
    }
    var locking = RailInterlockingSnapshotRecord.fromState(world, state(graph));
    var meta =
        new RailGraphSnapshotRecord(
            world, result.builtAt(), nodes.size(), graph.edges().size(), result.nodeSignature());
    return new GraphDelta(
        old,
        Nodes.between(old.signs(), nodes, dropped),
        Nodes.between(old.nodes(), nodes, dropped),
        released,
        Set.copyOf(removed),
        List.copyOf(changed),
        old.locking().filter(locking::equals).isPresent()
            ? Optional.empty()
            : Optional.of(locking.encode()),
        Optional.of(meta),
        false);
  }

  /** 末分量软删除保留现行牌子，只按已核实的旧图主键移除快照。提交后取消时仍可逐行还原。 */
  static GraphDelta clear(Stored old, Set<PendingRebuildCell> released) {
    var ids =
        old.nodes().stream().map(RailNodeRecord::nodeId).collect(Collectors.toUnmodifiableSet());
    return new GraphDelta(
        old,
        new Nodes(Set.of(), List.of()),
        new Nodes(ids, List.of()),
        released,
        old.edges().keySet(),
        List.of(),
        Optional.empty(),
        Optional.empty(),
        true);
  }

  /** 合并只允许改写实际走过的牌子。已被建牌或拆牌流程单独更新的旁线，不能用旧快照重写。 原位改号允许移除旧号，前提是现行行仍与原快照相同。 */
  void checkUnexplored(RailGraph explored) {
    for (var row : before.signs()) {
      if (current.removed().contains(row.nodeId()) && !before.nodes().contains(row)) {
        throw new IllegalStateException("存在未建图的其他节点，请保留并重新探索 " + row.nodeId());
      }
    }
    for (var row : current.changed()) {
      if (row.nodeType() != NodeType.AUTO_BLOCK && explored.findNode(row.nodeId()).isEmpty()) {
        throw new IllegalStateException("未探索区域的牌子已变化，请重新探索 " + row.nodeId());
      }
    }
  }

  /** 按节点编号删除旧行，按完整记录判断是否需要更新。 */
  record Nodes(Set<NodeId> removed, List<RailNodeRecord> changed) {
    static Nodes between(
        Set<RailNodeRecord> before, List<RailNodeRecord> local, Set<NodeId> removed) {
      Set<NodeId> dropped = new HashSet<>();
      for (var node : before) {
        if (removed.contains(node.nodeId())) {
          dropped.add(node.nodeId());
        }
      }
      return new Nodes(
          Set.copyOf(dropped), local.stream().filter(row -> !before.contains(row)).toList());
    }

    /** 每次按键删除或更新都会递增一次本世界仓库版本，即使最后回滚。 */
    long writes() {
      return (long) removed.size() + changed.size();
    }

    /** 只反转本次写过的主键。两份节点表可能有不同的旧值，不能从同一份图推断。 */
    Nodes inverse(Collection<RailNodeRecord> before) {
      Set<NodeId> inserted = new HashSet<>();
      changed.forEach(row -> inserted.add(row.nodeId()));
      List<RailNodeRecord> restore = new ArrayList<>();
      for (var row : before) {
        if (inserted.remove(row.nodeId()) || removed.contains(row.nodeId())) {
          restore.add(row);
        }
      }
      return new Nodes(Set.copyOf(inserted), List.copyOf(restore));
    }

    /** 事务提交后有新改牌：只撤销仍与本次写入一致的行。手写牌原位置已有新号时也不能放回旧号。 */
    Nodes stillOwned(Nodes forward, List<RailNodeRecord> live) {
      var actual = new HashMap<NodeId, RailNodeRecord>();
      var expected = new HashMap<NodeId, RailNodeRecord>();
      live.forEach(row -> actual.put(row.nodeId(), row));
      forward.changed.forEach(row -> expected.put(row.nodeId(), row));
      Set<NodeId> drop = new HashSet<>();
      for (var id : removed) {
        if (expected.get(id).equals(actual.get(id))) {
          drop.add(id);
        }
      }
      var occupied = new HashSet<RailBlockPos>();
      for (var row : live) {
        if (row.nodeType() != NodeType.AUTO_BLOCK
            && !drop.contains(row.nodeId())
            && !row.equals(expected.get(row.nodeId()))) {
          occupied.add(position(row));
        }
      }
      List<RailNodeRecord> restore =
          changed.stream()
              .filter(
                  row ->
                      java.util.Objects.equals(
                          expected.get(row.nodeId()), actual.get(row.nodeId())))
              .filter(
                  row -> row.nodeType() == NodeType.AUTO_BLOCK || !occupied.contains(position(row)))
              .toList();
      return new Nodes(Set.copyOf(drop), restore);
    }

    private static RailBlockPos position(RailNodeRecord row) {
      return new RailBlockPos(row.x(), row.y(), row.z());
    }

    void apply(UUID world, RailNodeRepository repository) {
      removed.forEach(id -> repository.delete(world, id));
      changed.forEach(repository::upsert);
    }
  }

  static GraphDelta prepare(
      LocalGraphPreview.Baseline base,
      RailGraphLocalEdit edit,
      List<RailNodeRecord> nodes,
      Set<RailNodeRecord> old,
      Set<PendingRebuildCell> released) {
    var world = base.inputs().world();
    var scope = edit.scope();
    var local = nodes.stream().filter(row -> scope.contains(row.nodeId())).toList();
    var dropped = edit.removed();
    Set<EdgeId> removed = new HashSet<>();
    List<RailEdgeRecord.Encoded> changed = new ArrayList<>();
    var previousEdges = new HashMap<EdgeId, RailEdgeRecord>();
    for (var id : edit.touchedEdges()) {
      var previous =
          edit.original()
              .findEdge(id)
              .map(edge -> RailEdgeRecord.fromGraph(world, edit.original(), edge));
      var next =
          edit.graph()
              .findEdge(id)
              .map(edge -> RailEdgeRecord.fromGraph(world, edit.graph(), edge));
      if (!previous.equals(next)) {
        previous.ifPresent(row -> previousEdges.put(id, row));
        next.ifPresentOrElse(row -> changed.add(row.encode()), () -> removed.add(id));
      }
    }
    var before = state(edit.original());
    var after = state(edit.graph());
    boolean same =
        before.expectedEdges().equals(after.expectedEdges())
            && before.coverage().equals(after.coverage())
            && before.exactZones().equals(after.exactZones());
    var snapshot = Nodes.between(old, local, dropped);
    boolean nodesChanged = !snapshot.removed().isEmpty() || !snapshot.changed().isEmpty();
    boolean snapshotChanged = nodesChanged || !same || !changed.isEmpty() || !removed.isEmpty();
    var stored =
        new Stored(
            world,
            base.currentRevision(),
            base.snapshotRevision(),
            Optional.of(base.snapshot()),
            base.stored(),
            old,
            Map.copyOf(previousEdges),
            same
                ? Optional.empty()
                : Optional.of(RailInterlockingSnapshotRecord.fromState(world, before)));
    return new GraphDelta(
        stored,
        Nodes.between(base.stored(), local, dropped),
        snapshot,
        released,
        Set.copyOf(removed),
        List.copyOf(changed),
        same
            ? Optional.empty()
            : Optional.of(RailInterlockingSnapshotRecord.fromState(world, after).encode()),
        snapshotChanged
            ? Optional.of(
                new RailGraphSnapshotRecord(
                    world,
                    Instant.now(),
                    nodes.size(),
                    edit.graph().edges().size(),
                    nodesChanged
                        ? RailGraphSignature.signatureForNodes(nodes)
                        : base.snapshot().nodeSignature()))
            : Optional.empty(),
        false);
  }

  private static RailInterlockingState state(RailGraph graph) {
    if (graph instanceof RailGraphInterlockingSupport support
        && support.interlockingState().available()) {
      return support.interlockingState();
    }
    throw new IllegalStateException("待提交图缺少联锁快照");
  }

  /** 调用方持有换图事务。任何基线不一致都中止，不回退到覆盖世界。 */
  void apply(StorageProvider provider) {
    var world = before.world();
    before.verify(provider);
    write(provider, world, current);
    if (!released.isEmpty()) {
      provider.railPendingRebuildCells().remove(world, released);
    }
  }

  private void write(StorageProvider provider, UUID world, Nodes signs) {
    signs.apply(world, provider.railNodes());
    snapshot.apply(world, provider.railSnapshotNodes());
    if (!removed.isEmpty() || !changed.isEmpty()) {
      provider.railEdges().applyChanges(world, removed, changed);
    }
    if (clearSnapshot) {
      provider.railInterlockingSnapshots().delete(world);
      provider.railGraphSnapshots().delete(world);
      return;
    }
    interlocking.ifPresent(row -> provider.railInterlockingSnapshots().saveEncoded(row));
    metadata.ifPresent(row -> provider.railGraphSnapshots().save(row));
  }

  /** 后台一次借还连接。复核必须在事务里再做一次，排队等连接期间玩家可能已取消或改牌。 取回数据库实际保存的时间精度，用于发布及换图被拒时识别本轮快照。 */
  Receipt commit(StorageProvider provider, Runnable verify) {
    return provider
        .transactionManager()
        .execute(
            () -> {
              verify.run();
              apply(provider);
              var world = before.world();
              var saved = provider.railGraphSnapshots().findByWorld(world);
              if (saved.isPresent() == clearSnapshot) {
                throw new IllegalStateException("写入后调度图快照状态异常");
              }
              var receipt =
                  new Receipt(
                      world,
                      saved,
                      before.currentRevision() + current.writes(),
                      before.snapshotRevision() + snapshot.writes());
              receipt.verifyNodes(provider);
              verify.run();
              return receipt;
            });
  }

  /** SQL 已归还连接。主线程只读版本号，不为核对写入结果重新借连接。 */
  record Receipt(
      UUID world,
      Optional<RailGraphSnapshotRecord> saved,
      long currentRevision,
      long snapshotRevision) {
    void verifyNodes(StorageProvider provider) {
      if (provider.railNodes().revision(world) != currentRevision
          || provider.railSnapshotNodes().revision(world) != snapshotRevision) {
        throw new IllegalStateException("写入期间节点表已变化，请重新构建");
      }
    }
  }

  /** 仅在提交后未能激活时于后台执行。撤销也按原主键列表进行，世界首建时还原为无快照。 有后继建图时拒绝覆盖它，现行牌子表则单独保留并发改牌。 */
  void undo(StorageProvider provider, Receipt receipt) {
    var world = before.world();
    var touched = new HashSet<>(removed);
    changed.forEach(edge -> touched.add(edge.row().edgeId()));
    var inserted = new HashSet<EdgeId>();
    var restore = new ArrayList<RailEdgeRecord.Encoded>();
    for (var id : touched) {
      var row = before.edges().get(id);
      if (row == null) {
        inserted.add(id);
      } else {
        restore.add(row.encode());
      }
    }
    var inverse =
        new GraphDelta(
            before,
            current.inverse(before.signs()),
            snapshot.inverse(before.nodes()),
            Set.of(),
            Set.copyOf(inserted),
            List.copyOf(restore),
            clearSnapshot || interlocking.isPresent()
                ? before.locking().map(RailInterlockingSnapshotRecord::encode)
                : Optional.empty(),
            clearSnapshot || metadata.isPresent() ? before.metadata() : Optional.empty(),
            false);
    provider
        .transactionManager()
        .execute(
            () -> {
              if (!world.equals(receipt.world())
                  || provider.railSnapshotNodes().revision(world) != receipt.snapshotRevision()
                  || !provider.railGraphSnapshots().findByWorld(world).equals(receipt.saved())) {
                throw new IllegalStateException("持久化快照已变化，拒绝覆盖后继建图");
              }
              var signs = provider.railNodes();
              long revision = signs.revision(world);
              Nodes restoreSigns =
                  revision == receipt.currentRevision() || inverse.current.writes() == 0
                      ? inverse.current
                      : inverse.current.stillOwned(current, signs.listByWorld(world));
              inverse.write(provider, world, restoreSigns);
              if (interlocking.isPresent() && before.locking().isEmpty()) {
                provider.railInterlockingSnapshots().delete(world);
              }
              if (metadata.isPresent() && before.metadata().isEmpty()) {
                provider.railGraphSnapshots().delete(world);
              }
              if (!released.isEmpty()) {
                provider.railPendingRebuildCells().restoreMissing(world, released);
              }
              new Receipt(
                      world,
                      receipt.saved(),
                      revision + restoreSigns.writes(),
                      receipt.snapshotRevision() + inverse.snapshot.writes())
                  .verifyNodes(provider);
              return null;
            });
  }
}
