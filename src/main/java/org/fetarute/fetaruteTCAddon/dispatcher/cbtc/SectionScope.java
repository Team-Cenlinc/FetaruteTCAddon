package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService.RailGraphStaleState;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService.TrackEdit;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.TrackSourceStamp;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;

/** 只给正在观察的会话沿用已证实无关的改轨。图构建、路由及新会话仍按原全局版本核验。 */
final class SectionScope {
  private record Revision(
      long version, TrackSourceStamp source, Optional<RailGraphStaleState> stale) {}

  private final RailGraphService graphs;
  private final UUID world;
  private final RailGraph graph;
  private volatile Revision accepted;
  private volatile Set<String> dependencies = Set.of();

  SectionScope(RailGraphService graphs, UUID world, RailGraph graph) {
    this.graphs = graphs;
    this.world = world;
    this.graph = graph;
    accepted =
        new Revision(graphs.snapshotVersion(), graphs.captureTrackSource(world), Optional.empty());
  }

  /** 与路径预览共用后台任务。扩展到整片可绕行路网和所有跨分量联锁，证据不全时保持全局失效。 */
  void prepare(NodeId start) {
    if (!(graph instanceof SimpleRailGraph simple)) {
      return;
    }
    var index = simple.interlockingState();
    if (!index.cellCoverageAvailable()
        || !index.coverage().complete()
        || index.worldId().filter(world::equals).isEmpty()
        || index.footprintCellsByEdge().size() != graph.edges().size()
        || graph.nodes().stream().anyMatch(n -> n.type() == NodeType.PORTAL)) {
      return;
    }
    var parts = simple.componentIndex();
    String home = parts.componentKey(start);
    if (home == null) {
      return;
    }
    for (var edge : graph.edges()) {
      var cells = index.footprintCellsByEdge().get(edge.id());
      if (cells == null || cells.isEmpty()) {
        return;
      }
    }
    var links = new HashMap<String, Set<String>>();
    for (var zone : index.exactZones().values()) {
      String a = parts.componentKey(zone.firstEdge().a());
      String b = parts.componentKey(zone.secondEdge().a());
      if (a == null || b == null) {
        return;
      }
      if (!a.equals(b)) {
        links.computeIfAbsent(a, ignored -> new HashSet<>()).add(b);
        links.computeIfAbsent(b, ignored -> new HashSet<>()).add(a);
      }
    }
    var pending = new ArrayDeque<String>();
    var seen = new HashSet<String>();
    pending.add(home);
    while (!pending.isEmpty()) {
      var key = pending.removeFirst();
      if (seen.add(key)) {
        pending.addAll(links.getOrDefault(key, Set.of()));
      }
    }
    dependencies = Set.copyOf(seen);
  }

  boolean relevant(EdgeId edge) {
    var scope = dependencies;
    if (scope.isEmpty() || !(graph instanceof SimpleRailGraph simple)) {
      return true;
    }
    var parts = simple.componentIndex();
    var key = parts.componentKey(edge.a());
    return key == null
        || !key.equals(parts.componentKey(edge.b()))
        || scope.contains(key)
        || !simple.interlockingState().expectedEdges().contains(edge);
  }

  /** 每个变化点都须能独立定位，并排除接到本线的平轨和坡道。混入一个未知点就不能续用。 */
  private boolean independent(Set<RailFootprintCell> cells) {
    if (cells.isEmpty() || !(graph instanceof SimpleRailGraph simple)) {
      return false;
    }
    var index = simple.interlockingState();
    for (var c : cells) {
      if (index.edgesForCell(c).isEmpty()) {
        return false;
      }
      for (int dx = -1; dx <= 1; dx++) {
        for (int dz = -1; dz <= 1; dz++) {
          if (Math.abs(dx) + Math.abs(dz) > 1) {
            continue;
          }
          for (int dy = -1; dy <= 1; dy++) {
            var cell = new RailFootprintCell(c.x() + dx, c.y() + dy, c.z() + dz);
            for (var edge : index.edgesForCell(cell)) {
              if (relevant(edge)) {
                return false;
              }
            }
          }
        }
      }
    }
    return true;
  }

  /** 编辑期间旧版本自然失效。只核销一次有明确来源的同步写入，拖动、漏报和换图均不能跳过。 */
  void completed(TrackEdit edit) {
    var prior = accepted;
    if (dependencies.isEmpty()
        || edit.before() != prior.version()
        || graphs.getSnapshot(world).filter(s -> s.graph() == graph).isEmpty()) {
      return;
    }
    Revision next;
    if (world.equals(edit.world())) {
      if (edit.epoch() != prior.source().epoch() + 1
          || edit.previous().orElse(null) != prior.stale().orElse(null)
          || !independent(edit.cells())) {
        return;
      }
      next =
          new Revision(
              edit.after(),
              new TrackSourceStamp(prior.source().sessionId(), edit.epoch()),
              Optional.of(edit.stale()));
    } else {
      next = new Revision(edit.after(), prior.source(), prior.stale());
    }
    if (current(next)) {
      accepted = next;
    }
  }

  /** 采样、制动和最终提交共用。失效标记即使内容相同也不能未经确认地替换。 */
  boolean current() {
    return current(accepted);
  }

  private boolean current(Revision revision) {
    if (graphs.snapshotVersion() != revision.version()
        || graphs.getStaleState(world).orElse(null) != revision.stale().orElse(null)) {
      return false;
    }
    try {
      graphs.validateTrackSource(world, revision.source());
      return true;
    } catch (RailGraphService.TrackSourceChangedException changed) {
      return false;
    }
  }
}
