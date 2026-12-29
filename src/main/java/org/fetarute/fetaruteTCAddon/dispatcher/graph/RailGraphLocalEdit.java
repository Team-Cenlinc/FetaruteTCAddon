package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockSpans;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphBuildOutcome;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResourceResolver;

/**
 * 局部维护的不可变候选。只允许删指定牌子及所属闭塞子段，或替换两个固定端点之间的单一路径。 不从最短路猜测维护边界，也不按全分量或运营商前缀批量删除。
 *
 * @param original 发起预览时的图
 * @param graph 待发布的完整图
 * @param explored 实际重走的轨道，单删时为空，禁止拿整图解除待重建封锁
 * @param operator 已经通过牌面与邻接范围核对的运营商编码
 * @param oldNodes 编辑前范围内的节点，含保留端点
 * @param oldEdges 编辑前范围内的边，含闭塞子段
 */
public record RailGraphLocalEdit(
    RailGraph original,
    RailGraph graph,
    Optional<RailGraph> explored,
    String operator,
    Set<NodeId> oldNodes,
    Set<EdgeId> oldEdges) {
  public RailGraphLocalEdit {
    oldNodes = Set.copyOf(oldNodes);
    oldEdges = Set.copyOf(oldEdges);
  }

  /** 旧的 delete here 也必须检查整个分量，最近的牌子只能用于找分量，不能代表分量的归属。 */
  public static RailGraphMerger.RemoveResult deleteComponent(RailGraph base, NodeId seed) {
    var removal = RailGraphMerger.removeComponents(base, Set.of(seed));
    Set<String> owners = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    for (var node : base.nodes()) {
      if (removal.graph().findNode(node.id()).isPresent()) {
        continue;
      }
      GraphSignReplacement.operator(node).ifPresent(owners::add);
    }
    if (owners.size() > 1) {
      throw new IllegalArgumentException(
          "连通分量含多个运营商 " + owners + "，请用 graph delete node 或 graph rebuild section");
    }
    return removal;
  }

  /** 单删不会跨越原节点接一条猜测的直连边。若旁边是未归属的道岔，须改用固定端点重扫。 */
  public static RailGraphLocalEdit delete(RailGraph base, NodeId id) {
    String owner = owner(base, id);
    Set<NodeId> drop = new HashSet<>(Set.of(id));
    Set<EdgeId> edges = new HashSet<>();
    Map<EdgeId, AutoBlockSpans.Span> spans = AutoBlockSpans.byNamedEdge(base);
    for (var span : spans.values()) {
      if (span.namedEdge().a().equals(id) || span.namedEdge().b().equals(id)) {
        drop.addAll(span.autoBlocks());
      }
    }
    for (NodeId node : drop) {
      for (RailEdge edge : base.edgesFrom(node)) {
        NodeId peer = other(edge, node);
        if (!drop.contains(peer)) {
          requireBoundaryOwner(base, peer, owner);
        }
        edges.add(edge.id());
      }
    }
    RailGraph next = RailGraphMerger.withoutParts(base, drop, edges);
    return new RailGraphLocalEdit(base, next, Optional.empty(), owner, drop, edges);
  }

  /** 至少有一端是手写牌子。另一端可以是经过归属核对的既有道岔，不能猜测两个无名道岔之间的归属。 */
  public static String sectionOwner(RailGraph base, NodeId from, NodeId to) {
    if (from.equals(to)) {
      throw new IllegalArgumentException("重建端点必须不同");
    }
    boolean switcher =
        base.findNode(from).filter(node -> node.type() == NodeType.SWITCHER).isPresent();
    String operator = owner(base, switcher ? to : from);
    requireBoundaryOwner(base, switcher ? from : to, operator);
    return operator;
  }

  /** 只允许完整且单一的现场链。旧图找不到通路时仅允许接回单删后的两个断头。 */
  public static RailGraphLocalEdit rebuild(
      RailGraph base, NodeId from, NodeId to, RailGraphBuildOutcome outcome) {
    String owner = sectionOwner(base, from, to);
    RailGraph scan = outcome.result().graph();
    if (!outcome.completion().canReplaceComponents()
        || outcome.continuation().isPresent()
        || !outcome.result().duplicateNodeIds().isEmpty()
        || !outcome.result().missingSwitcherJunctions().isEmpty()
        || !outcome.unterminatedDirections().isEmpty()
        || !state(scan).coverage().complete()
        || !state(scan).worldId().equals(state(base).worldId())) {
      throw new IllegalArgumentException("区间未完整测得、存在重复编号、缺少道岔牌或联锁足迹");
    }
    for (NodeId end : List.of(from, to)) {
      if (!base.findNode(end).equals(scan.findNode(end)) || scan.edgesFrom(end).size() != 1) {
        throw new IllegalArgumentException("未找到唯一且未变动的端点 " + end);
      }
    }
    List<NodeId> measured = chain(scan, from, to);
    if (measured.size() != scan.nodes().size() || measured.size() != scan.edges().size() + 1) {
      throw new IllegalArgumentException("现场区间存在分支或断路");
    }
    List<NodeId> previous = chain(base, from, to);
    Set<NodeId> inside = new HashSet<>(previous);
    inside.removeAll(Set.of(from, to));
    if (previous.isEmpty()) {
      var components = RailGraphService.componentIndexOf(base);
      if (components.componentKey(from).equals(components.componentKey(to))
          || base.edgesFrom(from).size() > 1
          || base.edgesFrom(to).size() > 1) {
        throw new IllegalArgumentException("旧路径经过分支，不能确定维护范围");
      }
    }
    Set<EdgeId> replaced = new HashSet<>();
    for (int i = 1; i < previous.size(); i++) {
      replaced.add(EdgeId.undirected(previous.get(i - 1), previous.get(i)));
    }
    for (NodeId id : inside) {
      checkInterior(base, scan, id, owner);
    }
    Map<RailBlockPos, NodeId> outside = new HashMap<>();
    for (RailNode node : base.nodes()) {
      if (!inside.contains(node.id()) && node.type() != NodeType.AUTO_BLOCK) {
        outside.put(GraphSignReplacement.position(node), node.id());
      }
    }
    Set<RailBlockPos> locations = new HashSet<>();
    for (RailNode node : scan.nodes()) {
      NodeId id = node.id();
      if (id.equals(from) || id.equals(to)) {
        continue;
      }
      checkInterior(scan, base, id, owner);
      if (base.findNode(id).isPresent() && !inside.contains(id)) {
        throw new IllegalArgumentException("区间外已有同名节点 " + id);
      }
      RailBlockPos pos = GraphSignReplacement.position(node);
      if (node.type() != NodeType.AUTO_BLOCK && (outside.containsKey(pos) || !locations.add(pos))) {
        throw new IllegalArgumentException("区间内外节点位置冲突 " + id);
      }
    }
    RailGraph remaining = RailGraphMerger.withoutParts(base, inside, replaced);
    RailGraph next = RailGraphMerger.appendOrReplaceComponents(remaining, scan).graph();
    if (!state(base).coverage().complete()) {
      next = RailGraphMerger.markInterlockingCatalogIncomplete(next);
    }
    Set<NodeId> scope = new HashSet<>(inside);
    scope.add(from);
    scope.add(to);
    return new RailGraphLocalEdit(base, next, Optional.of(scan), owner, scope, replaced);
  }

  /** 两端外侧允许接轨，中间遇分叉就停止；并行路径不可按长短任选。 */
  private static List<NodeId> chain(RailGraph graph, NodeId from, NodeId to) {
    List<NodeId> result = List.of();
    for (RailEdge first : graph.edgesFrom(from)) {
      List<NodeId> path = new ArrayList<>(List.of(from));
      NodeId node = other(first, from);
      RailEdge incoming = first;
      while (!node.equals(to) && !node.equals(from) && graph.edgesFrom(node).size() == 2) {
        path.add(node);
        for (RailEdge edge : graph.edgesFrom(node)) {
          if (edge.id().equals(incoming.id())) {
            continue;
          }
          incoming = edge;
          node = other(edge, node);
          break;
        }
      }
      if (!node.equals(to)) {
        continue;
      }
      if (!result.isEmpty()) {
        throw new IllegalArgumentException("端点间有多条路径，请缩小范围或先单删错号");
      }
      path.add(to);
      result = path;
    }
    return result;
  }

  private static NodeId other(RailEdge edge, NodeId node) {
    return edge.from().equals(node) ? edge.to() : edge.from();
  }

  private static String owner(RailGraph graph, NodeId id) {
    return graph
        .findNode(id)
        .flatMap(GraphSignReplacement::operator)
        .orElseThrow(() -> new IllegalArgumentException("找不到有明确运营商的手写牌子 " + id));
  }

  private static void requireOwner(RailGraph graph, NodeId id, String operator) {
    if (!operator.equalsIgnoreCase(owner(graph, id))) {
      throw new IllegalArgumentException("涉及其他运营商的节点 " + id);
    }
  }

  /** 道岔没有运营商编码。沿每一条岔线穿过相接的道岔和自动闭塞点，所有出口遇到的首块有名牌子都须同属本线。 */
  static void requireBoundaryOwner(RailGraph graph, NodeId id, String expected) {
    if (graph.findNode(id).filter(node -> node.type() == NodeType.SWITCHER).isEmpty()) {
      requireOwner(graph, id, expected);
      return;
    }
    var queue = new ArrayDeque<NodeId>();
    Set<NodeId> visited = new HashSet<>();
    queue.add(id);
    boolean found = false;
    while (!queue.isEmpty()) {
      NodeId current = queue.remove();
      if (!visited.add(current)) {
        continue;
      }
      var type = graph.findNode(current).orElseThrow().type();
      if (type != NodeType.AUTO_BLOCK && type != NodeType.SWITCHER) {
        requireOwner(graph, current, expected);
        found = true;
        continue;
      }
      if (graph.edgesFrom(current).size() < 2) {
        throw new IllegalArgumentException("道岔出口无法核对归属 " + current);
      }
      for (var edge : graph.edgesFrom(current)) {
        queue.add(other(edge, current));
      }
    }
    if (!found) {
      throw new IllegalArgumentException("无法确定道岔归属 " + id);
    }
  }

  private static void checkInterior(RailGraph graph, RailGraph other, NodeId id, String owner) {
    RailNode node = graph.findNode(id).orElseThrow();
    if (node.type() == NodeType.AUTO_BLOCK) {
      return;
    }
    if (node.type() == NodeType.SWITCHER && other.findNode(id).filter(node::equals).isPresent()) {
      return;
    }
    requireOwner(graph, id, owner);
  }

  private static RailInterlockingState state(RailGraph graph) {
    return graph instanceof RailGraphInterlockingSupport support
        ? support.interlockingState()
        : RailInterlockingState.unavailable();
  }

  /** 删除的编号（不含重测后仍存在的节点）。 */
  public Set<NodeId> removed() {
    Set<NodeId> result = new HashSet<>(oldNodes);
    result.removeIf(id -> graph.findNode(id).isPresent());
    return Set.copyOf(result);
  }

  /** 旧段与本次实测边的并集。保留同编号的边，长度、足迹或几何仍可能变化。 */
  public Set<EdgeId> touchedEdges() {
    Set<EdgeId> ids = new HashSet<>(oldEdges);
    explored.ifPresent(scan -> scan.edges().forEach(edge -> ids.add(edge.id())));
    return Set.copyOf(ids);
  }

  /** 写节点表时只能涉及这些编号，不能按整个世界覆盖当前牌子。 */
  public Set<NodeId> scope() {
    Set<NodeId> ids = new HashSet<>(oldNodes);
    explored.ifPresent(scan -> scan.nodes().forEach(node -> ids.add(node.id())));
    return Set.copyOf(ids);
  }

  /** 原位纠错曾让一格出现两个编号时，单删错号后应恢复该格剩下的同运营商登记。 */
  public Set<NodeId> registryScope() {
    if (explored.isPresent()) {
      return scope();
    }
    Set<RailBlockPos> deletedSigns = new HashSet<>();
    for (var id : removed()) {
      var node = original.findNode(id).orElseThrow();
      if (GraphSignReplacement.operator(node).isPresent()) {
        deletedSigns.add(GraphSignReplacement.position(node));
      }
    }
    Set<NodeId> ids = new HashSet<>(scope());
    Set<RailBlockPos> restored = new HashSet<>();
    for (var node : graph.nodes()) {
      var pos = GraphSignReplacement.position(node);
      if (!deletedSigns.contains(pos) || GraphSignReplacement.operator(node).isEmpty()) {
        continue;
      }
      requireOwner(graph, node.id(), operator);
      if (!restored.add(pos)) {
        throw new IllegalArgumentException("同格牌子归属不明确 " + pos);
      }
      ids.add(node.id());
    }
    return Set.copyOf(ids);
  }

  /** 核验并返回重走过或已离图的位置，不能顺带解除旁线在共用端点的待重建封锁。 */
  public Set<PendingRebuildCell> validatePending(Set<PendingRebuildCell> pending) {
    if (pending.isEmpty()) {
      return Set.of();
    }
    var released = new HashSet<PendingRebuildCell>();
    var before = state(original);
    var after = state(graph);
    var walked = explored.map(RailGraphLocalEdit::state);
    Set<NodeId> local = scope();
    for (var entry : pending) {
      var cell = entry.cell();
      var previous = before.edgesForCell(cell);
      var retained = after.edgesForCell(cell);
      boolean scanned = walked.filter(index -> !index.edgesForCell(cell).isEmpty()).isPresent();
      if (!scanned && !retained.isEmpty()) {
        continue;
      }
      if (!oldEdges.containsAll(previous)
          || entry.cause().filter(id -> !local.contains(id)).isPresent()
          || (previous.isEmpty() && !scanned)
          || (!scanned && !after.coverage().complete())) {
        throw new IllegalArgumentException("不能解除区间外或无法定位的待重建封锁 " + cell);
      }
      released.add(entry);
    }
    return Set.copyOf(released);
  }

  /** 后台算出需要在写库及发布前复查的占用资源和分量键，主线程不再遍历图。 */
  public record Impact(Set<OccupancyResource> resources, Set<String> changedComponentKeys) {
    public Impact {
      resources = Set.copyOf(resources);
      changedComponentKeys = Set.copyOf(changedComponentKeys);
    }
  }

  /** 核验保留边的联锁和足迹、其他运营商的连通性及已有运维覆盖。分量归属变化同时影响新旧两个键。 */
  public Impact validate(Predicate<EdgeId> overridden) {
    Set<OccupancyResource> resources = new HashSet<>();
    Set<String> changedKeys = new HashSet<>();
    Set<NodeId> scope = scope();
    scope.forEach(id -> resources.add(OccupancyResource.forNode(id)));
    explored.ifPresent(
        scan ->
            scan.edges()
                .forEach(
                    edge ->
                        resources.addAll(OccupancyResourceResolver.resourcesForEdge(graph, edge))));
    var before = RailGraphService.componentIndexOf(original);
    var after = RailGraphService.componentIndexOf(graph);
    Map<String, String> foreign = new HashMap<>();
    Map<String, String> inverse = new HashMap<>();
    for (RailNode node : original.nodes()) {
      if (!scope.contains(node.id())
          && !graph.findNode(node.id()).filter(node::equals).isPresent()) {
        throw new IllegalArgumentException("维护范围外的节点会变化 " + node.id());
      }
      if (graph.findNode(node.id()).isEmpty()) {
        continue;
      }
      String oldKey = before.componentKey(node.id());
      String newKey = after.componentKey(node.id());
      if (!oldKey.equals(newKey)) {
        changedKeys.add(oldKey);
        changedKeys.add(newKey);
      }
      if (GraphSignReplacement.operator(node)
              .filter(code -> !operator.equalsIgnoreCase(code))
              .isPresent()
          && (!foreign.computeIfAbsent(oldKey, k -> newKey).equals(newKey)
              || !inverse.computeIfAbsent(newKey, k -> oldKey).equals(oldKey))) {
        throw new IllegalArgumentException("会改变其他运营商的连通性 " + node.id());
      }
    }
    var oldState = state(original);
    var newState = state(graph);
    var named = AutoBlockSpans.namedEdgeBySubEdge(original);
    var current = AutoBlockSpans.representations(graph);
    for (RailEdge edge : original.edges()) {
      EdgeId id = edge.id();
      var occupied = OccupancyResourceResolver.resourcesForEdge(original, edge);
      if (oldEdges.contains(id)) {
        resources.addAll(occupied);
        EdgeId owner = named.getOrDefault(id, id);
        if ((original.isBlocked(id) && !graph.isBlocked(id))
            || (overridden.test(owner) && !current.containsKey(owner))
            || (overridden.test(id) && graph.findEdge(id).isEmpty() && !current.containsKey(id))) {
          throw new IllegalArgumentException("请先核对并处理原区间限速或封锁 " + owner);
        }
        continue;
      }
      if (!graph.findEdge(id).filter(edge::equals).isPresent()
          || original.isBlocked(id) != graph.isBlocked(id)
          || !Objects.equals(
              oldState.footprintCellsByEdge().get(id), newState.footprintCellsByEdge().get(id))
          || !oldState.zoneKeysForEdge(id).equals(newState.zoneKeysForEdge(id))
          || oldState.zoneKeysForEdge(id).stream()
              .anyMatch(key -> !oldState.zoneInfo(key).equals(newState.zoneInfo(key)))
          || !Objects.equals(original.trackGeometry().get(id), graph.trackGeometry().get(id))) {
        throw new IllegalArgumentException("区间外的边或联锁会变化 " + id);
      }
      if (!Set.copyOf(occupied)
          .equals(Set.copyOf(OccupancyResourceResolver.resourcesForEdge(graph, edge)))) {
        resources.addAll(occupied);
      }
    }
    return new Impact(resources, changedKeys);
  }
}
