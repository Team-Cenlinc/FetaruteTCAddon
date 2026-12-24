package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphInterlockingSupport;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPath;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPathFinder;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointKind;
import org.fetarute.fetaruteTCAddon.dispatcher.route.DynamicStopMatcher;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteStopDirectives;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry.RouteProgressEntry;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.interlink.ServerIdentity;

/** 把最近一次中间点经过事件随编组保存，供冷启动核验。交路索引只记上一个声明点，单靠它会把已经出清的站台重新占住。记录只补回经过事实，不代表到站、出清或任何可执行授权。 */
record PassageCheckpoint(String trainName, int index, NodeId node) implements StartupProgress {
  static final String TAG = "FTA_GRAPH_PASSAGE";
  private static final String RUN = "FTA_RUN_ID";
  private static final Set<String> IDENTITY_KEYS =
      Set.of(
          TAG,
          RUN,
          TrainSpawnTagInitializer.TAG_TRAIN_UID,
          RouteProgressRegistry.TAG_ROUTE_ID,
          RouteProgressRegistry.TAG_ROUTE_INDEX,
          RouteProgressRegistry.TAG_ROUTE_UPDATED_AT,
          RouteProgressRegistry.TAG_TRAIN_NAME);

  /** 启动核验只能穿过普通区间点或自动点，不能借用道岔或咽喉推断方向。 */
  static boolean simpleIntermediate(RailGraph graph, NodeId id, RailNode node) {
    return graph.edgesFrom(id).size() == 2
        && (node.type() == NodeType.AUTO_BLOCK
            || node.type() == NodeType.WAYPOINT
                && node.waypointMetadata()
                    .filter(m -> m.kind() == WaypointKind.INTERVAL)
                    .isPresent());
  }

  /** 现场占用已原子提交才发布；失败重试重新核对实占，不能复用上一次的候选。 */
  @Override
  public void restore(RouteProgressRegistry registry, Instant now, Consumer<String> log) {
    if (registry.updateLastPassedGraphNode(trainName, node, now)) {
      log.accept(
          "SMART_STARTUP_PASSAGE_RESTORED train="
              + trainName
              + " index="
              + index
              + " node="
              + node);
    }
  }

  /** 只有经过事件写入。换车次、跨服、换世界、交路变更或同索引重新提交都会使原记录失配。 */
  static void record(
      RuntimeTrainHandle train,
      Optional<RouteProgressEntry> progress,
      SignNodeDefinition definition) {
    var properties = train.properties();
    var prefix =
        progress
            .filter(
                entry ->
                    definition.nodeType() == NodeType.WAYPOINT
                        || definition.nodeType() == NodeType.AUTO_BLOCK)
            .flatMap(entry -> prefix(train, entry));
    if (prefix.isEmpty()) {
      TrainTagHelper.removeTagKey(properties, TAG);
      return;
    }
    TrainTagHelper.writeTag(properties, TAG, prefix.get() + definition.nodeId().value());
  }

  private static Optional<String> prefix(RuntimeTrainHandle train, RouteProgressEntry entry) {
    if (entry.routeUuid() == null || entry.nextTarget().isEmpty()) {
      return Optional.empty();
    }
    TrainProperties properties = train.properties();
    var uid = TrainTagHelper.readUuidTag(properties, TrainSpawnTagInitializer.TAG_TRAIN_UID);
    var epoch = TrainTagHelper.readLongTag(properties, RouteProgressRegistry.TAG_ROUTE_UPDATED_AT);
    if (uid.isEmpty() || epoch.isEmpty()) {
      return Optional.empty();
    }
    return prefix(train, entry, uid.get(), epoch.get());
  }

  /** 恢复时只从逐节核对过的同一份快照生成前缀，不再从属性并集多次读身份。 */
  private static Optional<String> verifiedPrefix(
      RuntimeTrainHandle train, RouteProgressEntry entry, java.util.Map<String, String> tags) {
    String rawUid = tags.get(TrainSpawnTagInitializer.TAG_TRAIN_UID);
    String rawEpoch = tags.get(RouteProgressRegistry.TAG_ROUTE_UPDATED_AT);
    if (rawUid == null || rawEpoch == null) {
      return Optional.empty();
    }
    try {
      UUID uid = UUID.fromString(rawUid);
      long epoch = Long.parseLong(rawEpoch);
      if (!uid.toString().equals(rawUid) || !Long.toString(epoch).equals(rawEpoch)) {
        return Optional.empty();
      }
      return prefix(train, entry, uid, epoch);
    } catch (IllegalArgumentException ex) {
      return Optional.empty();
    }
  }

  private static Optional<String> prefix(
      RuntimeTrainHandle train, RouteProgressEntry entry, UUID uid, long epoch) {
    UUID world = train.worldId();
    String server = ServerIdentity.id().orElse("");
    if (world == null
        || (world.getMostSignificantBits() == 0L && world.getLeastSignificantBits() == 0L)
        || server.contains("|")
        || entry.routeId().value().contains("|")
        || entry.nextTarget().get().value().contains("|")) {
      return Optional.empty();
    }
    return Optional.of(
        server
            + "|"
            + world
            + "|"
            + uid
            + "|"
            + entry.routeUuid()
            + "|"
            + entry.routeId().value()
            + "|"
            + entry.currentIndex()
            + "|"
            + epoch
            + "|"
            + entry.nextTarget().get().value()
            + "|");
  }

  /** 验证经过记录和连续实占。除严格核实的紧邻无动作 PASS 外，记录必须在当前交路段内。 */
  static Optional<StartupProgress> verify(
      RuntimeTrainHandle train,
      RouteProgressEntry entry,
      RouteDefinition route,
      RouteDefinitionCache definitions,
      RailGraph graph,
      RailGraphPathFinder finder,
      Collection<RailFootprintCell> cells,
      LiveBodyReleaseFloor.Coverage coverage,
      Consumer<String> log) {
    int index = entry.currentIndex();
    var properties = train.properties();
    var value = TrainTagHelper.readTagValue(properties, TAG);
    if (value.isEmpty()
        && (coverage.edges().size() < 3
            || ServerIdentity.id().isPresent()
            || train.isMoving()
            || entry
                .nextTarget()
                .map(NodeId::value)
                .filter(id -> id.equals(properties.getDestination()))
                .isEmpty())) {
      return Optional.empty();
    }
    if (!coverage.complete()
        || index < 0
        || index + 1 >= route.waypoints().size()
        || !entry.nextTarget().equals(Optional.of(route.waypoints().get(index + 1)))
        || !entry.routeId().equals(route.id())
        || !entry.lastPassedGraphNode().equals(Optional.of(route.waypoints().get(index)))) {
      return rejected(
          entry, log, coverage.complete() ? "route-context" : coverage.incompleteReason());
    }
    // 每节车厢只做一遍完整标签核对，防止拆编后靠标签并集恢复。
    var tags = TrainTagHelper.uniformTags(properties, IDENTITY_KEYS);
    if (tags.isEmpty() || entry.routeUuid() == null) {
      return rejected(entry, log, "identity");
    }
    var verified = tags.get();
    var prefix = verifiedPrefix(train, entry, verified);
    if (prefix.isEmpty()
        || !entry.routeUuid().toString().equals(verified.get(RouteProgressRegistry.TAG_ROUTE_ID))
        || !Integer.toString(index).equals(verified.get(RouteProgressRegistry.TAG_ROUTE_INDEX))
        || !value.equals(Optional.ofNullable(verified.get(TAG)))) {
      return rejected(entry, log, "identity");
    }
    if (value.isEmpty()) {
      // 无跨服来源证明的旧车只支持本地重建，且不能把缺失或不一致的车厢标签当成有效存档。
      var run = TrainTagHelper.readUuidTag(properties, RUN);
      if (run.isEmpty()
          || !run.get().toString().equals(verified.get(RUN))
          || !entry.trainName().equals(verified.get(RouteProgressRegistry.TAG_TRAIN_NAME))) {
        return Optional.empty();
      }
      return approach(train, entry, route, graph, finder, cells, coverage, log);
    }
    if (!value.get().startsWith(prefix.get())) {
      return rejected(entry, log, "checkpoint-scope");
    }
    String saved = value.get().substring(prefix.get().length());
    if (saved.isBlank() || saved.contains("|")) {
      return rejected(entry, log, "invalid-node");
    }
    NodeId passed = NodeId.of(saved);
    var candidate =
        finder.shortestPath(
            graph,
            route.waypoints().get(index),
            route.waypoints().get(index + 1),
            RailGraphPathFinder.Options.shortestDistance());
    if (candidate.isEmpty()) {
      return rejected(entry, log, "no-path");
    }
    var path = candidate.get();
    if (!localPath(graph, path)) {
      return rejected(entry, log, "non-local-path");
    }
    int position = path.nodes().indexOf(passed);
    if (position < 0
        && graph
            .findNode(path.from())
            .filter(n -> n.type() == NodeType.STATION || n.type() == NodeType.WAYPOINT)
            .isPresent()
        && confirmsMissedPass(
            train, entry, route, definitions, graph, finder, cells, coverage, passed)) {
      return Optional.of(new MissedPass(train, entry, route, passed));
    }
    int first = position + 1 - coverage.edges().size();
    if (position <= 0
        || position >= path.edges().size()
        || first < 0
        || coverage.edges().isEmpty()) {
      return rejected(entry, log, "outside-leg");
    }
    if (position == path.edges().size() - 1
        && plainInterval(graph, passed)
        && plainInterval(graph, path.to())
        && path.to().value().equals(properties.getDestination())
        && definitions
            .findStop(route.id(), index + 1)
            .filter(
                stop ->
                    stop.routeId().equals(entry.routeUuid())
                        && RouteStopDirectives.plainWaypointPass(stop, path.to()))
            .isPresent()
        && onFinalApproach(graph, path, cells, coverage)) {
      return Optional.of(new PassageCheckpoint(entry.trainName(), index, passed));
    }
    // 只恢复截至经过点的事实。车头所在边远端的分岔仍由新一轮进路授权裁决。
    for (int i = 0; i <= position; i++) {
      NodeId id = path.nodes().get(i);
      var node = graph.findNode(id);
      if (node.isEmpty()
          || node.get().type() == NodeType.PORTAL
          || node.get().type() == NodeType.SWITCHER) {
        return rejected(entry, log, "complex-node:" + id.value());
      }
      if (i == 0) {
        continue;
      }
      if (!simpleIntermediate(graph, id, node.get())) {
        return rejected(entry, log, "branch:" + id.value());
      }
    }
    if (coverage.edges().size() == 2
        ? !confirmsBoundary(
            graph,
            cells,
            path.edges().get(position - 1).id(),
            path.edges().get(position).id(),
            false)
        : !coverage.uniquelyLocated(graph, cells)) {
      return rejected(entry, log, "ambiguous-body");
    }
    for (int i = first; i <= position; i++) {
      if (!coverage.edges().contains(path.edges().get(i).id())) {
        log.accept(
            "SMART_STARTUP_PASSAGE_REJECTED train="
                + entry.trainName()
                + " index="
                + index
                + " node="
                + passed
                + " next="
                + entry.nextTarget().orElseThrow()
                + " reason=body-mismatch missingEdge="
                + path.edges().get(i).id());
        return Optional.empty();
      }
    }
    return Optional.of(new PassageCheckpoint(entry.trainName(), index, passed));
  }

  /** 经过标签只证明本服本世界的位置，不跨越传送门复用。 */
  private static boolean localPath(RailGraph graph, RailGraphPath path) {
    for (var id : path.nodes()) {
      var node = graph.findNode(id);
      if (node.isEmpty() || node.get().type() == NodeType.PORTAL) {
        return false;
      }
    }
    return true;
  }

  /** 已有经过记录恰为固定 PASS 前一个点，整列完全处于离开该点的最后一条直连边或横跨目标。 此时道岔已在两点之外，只承认记录中的位置，不推断走过哪条岔路，也不代办目标 PASS。 */
  static boolean onFinalApproach(
      RailGraph graph,
      RailGraphPath path,
      Collection<RailFootprintCell> cells,
      LiveBodyReleaseFloor.Coverage coverage) {
    if (!coverage.complete() || path.edges().isEmpty() || coverage.edges().size() > 2) {
      return false;
    }
    var approach = path.edges().get(path.edges().size() - 1).id();
    if (!coverage.edges().contains(approach)) {
      return false;
    }
    if (coverage.edges().size() == 1) {
      return coverage.uniquelyLocated(graph, cells);
    }
    for (var edge : graph.edgesFrom(path.to())) {
      if (!edge.id().equals(approach)
          && coverage.edges().contains(edge.id())
          && !graph.isBlocked(edge.id())) {
        return confirmsBoundary(graph, cells, edge.id(), approach, false);
      }
    }
    return false;
  }

  /**
   * 未保存经过记录的老车，只有实车仍跨在首个道岔前的普通区间点上时才可定位。 要求来向到该点之间无分岔、车头唯一位于岔前边，且同时有区间点共用格和独立的来向采样。
   * 道岔邻边只用于保留车体实占，不从车头外伸部分猜测岔后方向，不推进交路索引。
   */
  private static Optional<StartupProgress> approach(
      RuntimeTrainHandle train,
      RouteProgressEntry entry,
      RouteDefinition route,
      RailGraph graph,
      RailGraphPathFinder finder,
      Collection<RailFootprintCell> cells,
      LiveBodyReleaseFloor.Coverage coverage,
      Consumer<String> log) {
    var origin = route.waypoints().get(entry.currentIndex());
    var target = entry.nextTarget().orElseThrow();
    if (origin.equals(target)
        || graph
            .findNode(origin)
            .filter(n -> n.type() == NodeType.STATION || n.type() == NodeType.WAYPOINT)
            .isEmpty()) {
      return Optional.empty();
    }
    var path =
        finder.shortestPath(graph, origin, target, RailGraphPathFinder.Options.shortestDistance());
    if (path.isEmpty() || !localPath(graph, path.get())) {
      return Optional.empty();
    }
    var head =
        train
            .railState()
            .map(state -> state.railBlock())
            .filter(block -> block.getWorld().getUID().equals(train.worldId()))
            .map(block -> new RailFootprintCell(block.getX(), block.getY(), block.getZ()));
    if (head.isEmpty()) {
      return Optional.empty();
    }
    var confirmed = approachNode(graph, path.get(), cells, coverage, head.get());
    if (confirmed.isEmpty()) {
      return rejected(
          entry,
          log,
          "unconfirmed-approach head=" + head.get() + " edges=" + coverage.edges().size());
    }
    return Optional.of(
        new PassageCheckpoint(entry.trainName(), entry.currentIndex(), confirmed.get()));
  }

  /** 所有采样都必须落在来向、岔前边或紧邻道岔上。不得把别的区间、第二个道岔或单个重合格当作经过。 */
  static Optional<NodeId> approachNode(
      RailGraph graph,
      RailGraphPath path,
      Collection<RailFootprintCell> cells,
      LiveBodyReleaseFloor.Coverage coverage,
      RailFootprintCell head) {
    if (!(graph instanceof RailGraphInterlockingSupport support)
        || !coverage.complete()
        || !cells.contains(head)) {
      return Optional.empty();
    }
    int i = 1;
    while (i < path.edges().size() && plainInterval(graph, path.nodes().get(i))) {
      i++;
    }
    if (i < 2 || i >= path.edges().size()) {
      return Optional.empty();
    }
    NodeId junction = path.nodes().get(i);
    if (graph.findNode(junction).filter(n -> n.type() == NodeType.SWITCHER).isEmpty()) {
      return Optional.empty();
    }
    var incoming = path.edges().get(i - 2).id();
    var approach = path.edges().get(i - 1).id();
    var state = support.interlockingState();
    var headHits = state.edgesForCell(head);
    if (headHits.size() != 1 || !headHits.contains(approach)) {
      return Optional.empty();
    }
    for (var edge : coverage.edges()) {
      if (!edge.equals(incoming) && !edge.a().equals(junction) && !edge.b().equals(junction)) {
        return Optional.empty();
      }
    }
    boolean behind = false;
    boolean crossing = false;
    boolean junctionContact = false;
    for (var cell : cells) {
      var hits = state.edgesForCell(cell);
      if (hits.isEmpty()) {
        return Optional.empty();
      }
      if (hits.contains(approach) && hits.size() > 2) {
        junctionContact = true;
      }
      if (hits.contains(incoming)) {
        if (hits.size() == 1) {
          behind = true;
        } else if (hits.size() == 2 && hits.contains(approach)) {
          crossing = true;
        } else {
          return Optional.empty();
        }
      }
    }
    return behind && crossing && junctionContact
        ? Optional.of(path.nodes().get(i - 1))
        : Optional.empty();
  }

  /**
   * 仅补一个无动作的普通 PASS。要求存档记着它紧邻的下游区间点，且实车横跨该点、两侧均有 独立足迹。仅凭路径更短、单格同时命中两边、相邻车的位置或车头朝向均不成立。
   * 车身前方的道岔仍由正常进路申请负责，经过点到漏记点之间不允许有分岔。
   */
  private static boolean confirmsMissedPass(
      RuntimeTrainHandle train,
      RouteProgressEntry entry,
      RouteDefinition route,
      RouteDefinitionCache definitions,
      RailGraph graph,
      RailGraphPathFinder finder,
      Collection<RailFootprintCell> cells,
      LiveBodyReleaseFloor.Coverage coverage,
      NodeId passed) {
    int next = entry.currentIndex() + 1;
    var nodes = route.waypoints();
    NodeId missed = nodes.get(next);
    if (next + 1 >= nodes.size()
        || coverage.edges().size() != 2
        || !missed.value().equals(train.properties().getDestination())
        || nodes.contains(passed)
        || nodes.get(next - 1).equals(nodes.get(next + 1))
        || nodes.indexOf(missed) != nodes.lastIndexOf(missed)
        || !plainInterval(graph, missed)
        || !plainInterval(graph, passed)
        || definitions
            .findStop(route.id(), next)
            .filter(
                stop ->
                    stop.routeId().equals(entry.routeUuid())
                        && RouteStopDirectives.plainWaypointPass(stop, missed))
            .isEmpty()
        || definitions
            .findStop(route.id(), next + 1)
            .filter(
                stop ->
                    stop.routeId().equals(entry.routeUuid())
                        && !DynamicStopMatcher.isDynamicStop(stop))
            .isEmpty()) {
      return false;
    }
    NodeId target = nodes.get(next + 1);
    var outbound =
        finder.shortestPath(graph, missed, target, RailGraphPathFinder.Options.shortestDistance());
    if (outbound.isEmpty()
        || outbound.get().edges().size() < 2
        || !localPath(graph, outbound.get())
        || !outbound.get().nodes().get(1).equals(passed)
        || !RuntimeDispatchService.passesThroughWithoutReversal(
            finder, graph, nodes.get(next - 1), missed, target)) {
      return false;
    }
    var before = outbound.get().edges().get(0).id();
    var after = outbound.get().edges().get(1).id();
    if (!coverage.edges().contains(before) || !coverage.edges().contains(after)) {
      return false;
    }
    return confirmsBoundary(graph, cells, before, after, true);
  }

  /** 两条已知相邻边在牌下共用一个轨道格。这个格保留两侧实占，但不能单独证明越过该点。 已有经过记录也必须有独占出边的采样，补 PASS 时还要求独占入边的采样。 */
  private static boolean confirmsBoundary(
      RailGraph graph,
      Collection<RailFootprintCell> cells,
      EdgeId before,
      EdgeId after,
      boolean requireBoth) {
    if (!(graph instanceof RailGraphInterlockingSupport support) || cells == null) {
      return false;
    }
    var state = support.interlockingState();
    boolean hasBefore = false;
    boolean hasAfter = false;
    for (var cell : cells) {
      var hits = state.edgesForCell(cell);
      if (hits.isEmpty()
          || hits.size() > 2
          || (hits.size() == 2 && !(hits.contains(before) && hits.contains(after)))) {
        return false;
      }
      if (hits.size() == 1) {
        hasBefore |= hits.contains(before);
        hasAfter |= hits.contains(after);
      }
    }
    return hasAfter && (!requireBoth || hasBefore);
  }

  private static boolean plainInterval(RailGraph graph, NodeId id) {
    return graph
        .findNode(id)
        .filter(node -> node.type() == NodeType.WAYPOINT && simpleIntermediate(graph, id, node))
        .isPresent();
  }

  /** 与实占一起提交。换代后以新索引保存真实经过点，立即再次重启也不重放推进或班次事件。 */
  record MissedPass(
      RuntimeTrainHandle train, RouteProgressEntry previous, RouteDefinition route, NodeId node)
      implements StartupProgress {
    @Override
    public void restore(RouteProgressRegistry registry, Instant now, Consumer<String> log) {
      int next = previous.currentIndex() + 1;
      var updated =
          registry.recordArrival(
              previous.trainName(),
              previous.routeUuid(),
              route,
              next,
              route.waypoints().get(next),
              train.properties(),
              now);
      registry.updateLastPassedGraphNode(previous.trainName(), node, now);
      prefix(train, updated)
          .ifPresent(
              scope -> TrainTagHelper.writeTag(train.properties(), TAG, scope + node.value()));
      log.accept(
          "SMART_STARTUP_PASS_RESTORED train="
              + previous.trainName()
              + " index="
              + next
              + " pass="
              + route.waypoints().get(next)
              + " node="
              + node);
    }
  }

  /** 只在重建时说明有存档却不能使用的原因，避免在信号周期打印整列标签。 */
  private static Optional<StartupProgress> rejected(
      RouteProgressEntry entry, Consumer<String> log, String reason) {
    log.accept(
        "SMART_STARTUP_PASSAGE_REJECTED train="
            + entry.trainName()
            + " index="
            + entry.currentIndex()
            + " reason="
            + reason);
    return Optional.empty();
  }
}
