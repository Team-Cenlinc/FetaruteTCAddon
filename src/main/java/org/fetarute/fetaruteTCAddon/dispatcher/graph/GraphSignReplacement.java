package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockSpans;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointMetadata;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignTextParser;

/** 按方块位置核对建图前后的手写牌子。坐标只用来找候选，新旧两侧还要分别核对运营商和相邻区间。 道岔、传送门与自动闭塞锚点可和牌子同格，不参与改号推断。 */
final class GraphSignReplacement {
  private GraphSignReplacement() {}

  static RailBlockPos position(RailNode node) {
    var v = node.worldPosition();
    return new RailBlockPos(v.getBlockX(), v.getBlockY(), v.getBlockZ());
  }

  /** 只接受插件识别的牌子编码，存储的运营商与编码矛盾时不能据此授权移除。 */
  static Optional<String> operator(RailNode node) {
    if (node.type() != NodeType.STATION
        && node.type() != NodeType.WAYPOINT
        && node.type() != NodeType.DEPOT) {
      return Optional.empty();
    }
    return SignTextParser.parseWaypointLike(node.id().value(), node.type())
        .flatMap(definition -> definition.waypointMetadata())
        .map(WaypointMetadata::operator)
        .filter(
            code ->
                node.waypointMetadata()
                    .map(meta -> code.equalsIgnoreCase(meta.operator()))
                    .orElse(true));
  }

  private static Map<RailBlockPos, Set<NodeId>> signs(RailGraph graph) {
    Map<RailBlockPos, Set<NodeId>> signs = new HashMap<>();
    for (RailNode node : graph.nodes()) {
      if (operator(node).isPresent()) {
        signs.computeIfAbsent(position(node), ignored -> new HashSet<>()).add(node.id());
      }
    }
    return signs;
  }

  /** 同址唯一新牌替换同一运营商的旧号。旧图已同时收录正误两号时也能清掉错号。 扫描不全或存在歧义时保留原快照，不能把两个身份一起写回注册表。 */
  static Set<NodeId> obsolete(RailGraph before, RailGraph scan, boolean complete) {
    var previous = signs(before);
    Map<NodeId, NodeId> changes = new HashMap<>();
    signs(scan)
        .forEach(
            (pos, ids) -> {
              Set<NodeId> missing = new HashSet<>(previous.getOrDefault(pos, Set.of()));
              missing.removeIf(id -> scan.findNode(id).isPresent());
              if (missing.isEmpty()) {
                return;
              }
              if (!complete || missing.size() != 1 || ids.size() != 1) {
                throw new IllegalArgumentException("无法唯一确认原位改号，请完整重扫或核对同格牌子 " + pos);
              }
              NodeId old = missing.iterator().next();
              NodeId next = ids.iterator().next();
              String owner = operator(before.findNode(old).orElseThrow()).orElseThrow();
              if (!operator(scan.findNode(next).orElseThrow())
                      .filter(owner::equalsIgnoreCase)
                      .isPresent()
                  || before.findNode(next).filter(n -> !position(n).equals(pos)).isPresent()) {
                throw new IllegalArgumentException("原位改号涉及其他运营商或异地同号 " + old + " → " + next);
              }
              changes.put(old, next);
            });
    if (changes.isEmpty()) {
      return Set.of();
    }
    Set<NodeId> drop = new HashSet<>(changes.keySet());
    var scanned = AutoBlockSpans.representations(scan);
    AutoBlockSpans.representations(before)
        .forEach(
            (edge, path) -> {
              if (!changes.containsKey(edge.a()) && !changes.containsKey(edge.b())) {
                return;
              }
              NodeId changed = changes.containsKey(edge.a()) ? edge.a() : edge.b();
              NodeId peer = changed.equals(edge.a()) ? edge.b() : edge.a();
              String owner = operator(before.findNode(changed).orElseThrow()).orElseThrow();
              RailGraphLocalEdit.requireBoundaryOwner(before, peer, owner);
              NodeId a = changes.getOrDefault(edge.a(), edge.a());
              NodeId b = changes.getOrDefault(edge.b(), edge.b());
              if (a.equals(b) || !scanned.containsKey(EdgeId.undirected(a, b))) {
                throw new IllegalArgumentException("改号未重新测得原相邻区间，请用区间重建 " + edge);
              }
              for (NodeId id : path) {
                if (AutoBlockSpans.isAutoBlock(before, id)) {
                  drop.add(id);
                }
              }
            });
    return Set.copyOf(drop);
  }
}
