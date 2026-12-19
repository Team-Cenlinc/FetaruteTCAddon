package org.fetarute.fetaruteTCAddon.dispatcher.graph.debug;

import java.time.Instant;
import java.util.*;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.*;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockSpans;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;

/** 待重建区间的只读明细，按有名区间和原因归并，保留全部定位位置与首次记录时间。 */
public final class PendingRebuildDiagnostics {
  private PendingRebuildDiagnostics() {}

  public record Entry(
      Optional<EdgeId> edge,
      String reason,
      Optional<NodeId> cause,
      List<RailFootprintCell> positions,
      Optional<Instant> firstSeen) {
    public Entry {
      positions = List.copyOf(positions);
    }
  }

  private record Key(Optional<EdgeId> edge, String reason, Optional<NodeId> cause) {}

  /** 不读取现场轨道或数据库；图已经撤回时仍显示待重建位置，不猜所属区间。 */
  public static List<Entry> inspect(RailGraphService graphs, UUID world) {
    Map<Key, Entry> result = new LinkedHashMap<>();
    Map<EdgeId, EdgeId> named =
        graphs
            .getSnapshot(world)
            .map(snapshot -> AutoBlockSpans.namedEdgeBySubEdge(snapshot.graph()))
            .orElse(Map.of());
    for (var pending : graphs.pendingRebuildCells(world)) {
      Set<EdgeId> affected = new HashSet<>();
      graphs
          .edgesAffectedByCells(world, Set.of(pending.cell()))
          .forEach(edge -> affected.add(named.getOrDefault(edge, edge)));
      String reason = pending.cause().isPresent() ? "sign" : "track";
      if (affected.isEmpty()) {
        add(
            result,
            new Key(Optional.empty(), reason, pending.cause()),
            List.of(pending.cell()),
            pending.firstSeen());
      } else {
        affected.forEach(
            edge ->
                add(
                    result,
                    new Key(Optional.of(edge), reason, pending.cause()),
                    List.of(pending.cell()),
                    pending.firstSeen()));
      }
    }
    graphs
        .trackGeometryIssues(world)
        .forEach(
            (edge, issue) -> {
              String reason = "geometry-" + issue.status().name().toLowerCase(Locale.ROOT);
              List<RailFootprintCell> position = issue.sample().map(List::of).orElse(List.of());
              add(
                  result,
                  new Key(Optional.of(named.getOrDefault(edge, edge)), reason, Optional.empty()),
                  position,
                  Optional.of(issue.since()));
            });
    return result.values().stream()
        .sorted(
            Comparator.comparing(
                    (Entry entry) ->
                        entry
                            .edge()
                            .map(edge -> edge.a().value() + "\n" + edge.b().value())
                            .orElse(""))
                .thenComparing(Entry::reason)
                .thenComparing(entry -> entry.cause().map(NodeId::value).orElse("")))
        .toList();
  }

  private static void add(
      Map<Key, Entry> entries, Key key, List<RailFootprintCell> cells, Optional<Instant> since) {
    Entry before = entries.get(key);
    TreeSet<RailFootprintCell> positions = new TreeSet<>(cells);
    if (before != null) {
      positions.addAll(before.positions());
      since =
          before.firstSeen().isEmpty() || since.isEmpty()
              ? Optional.empty()
              : Optional.of(
                  before.firstSeen().get().isBefore(since.get())
                      ? before.firstSeen().get()
                      : since.get());
    }
    entries.put(
        key, new Entry(key.edge(), key.reason(), key.cause(), List.copyOf(positions), since));
  }
}
