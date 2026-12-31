package org.fetarute.fetaruteTCAddon.editor;

import static org.fetarute.fetaruteTCAddon.editor.EditorJson.*;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.zip.GZIPOutputStream;
import org.fetarute.fetaruteTCAddon.company.api.StationDirectory;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.*;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.control.EdgeOverrideRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.portal.PortalLink;
import org.fetarute.fetaruteTCAddon.dispatcher.node.*;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignTextParser;

/** 一次请求的跨世界路网。只在会话线程上投影不可变快照，节点按世界和节点号定位。 每条边用两个全局下标引用已发送的节点，避免反复发送长节点号。 */
final class EditorGraph {
  private static final Gson JSON = new Gson();
  private static final int PAGE_ROWS = 2048;
  private static final int PAGE_BYTES = 512 * 1024;
  // base64url 后最多 120 KiB，给签名内的信封及分页信息留出空间。
  private static final int GZIP_BYTES = 90 * 1024;
  private static final int MAX_ROWS = 120000;
  private Optional<Transfer> active = Optional.empty();

  /** 主线程两次核对该标记，目录、拓扑、覆盖、传送门或管理范围变化均禁止拼页。 */
  record Stamp(long graph, long companies, long portals, Set<UUID> managed, boolean all) {
    Stamp {
      managed = Set.copyOf(managed);
    }
  }

  private record Point(
      UUID world,
      String id,
      NodeType type,
      double x,
      double y,
      double z,
      boolean stale,
      String stationName) {}

  private record Segment(
      int from,
      int to,
      int lengthBlocks,
      double baseSpeed,
      double speed,
      boolean bidirectional,
      boolean blocked,
      boolean portal) {}

  /** 只压缩本次已授权的拓扑。游标、会话凭据和外部请求参数均不进入压缩流。 */
  private record Items(List<Point> nodes, List<Segment> edges) {
    Optional<String> gzip() throws IOException {
      byte[] json = JSON.toJson(this).getBytes(StandardCharsets.UTF_8);
      if (json.length > PAGE_BYTES) {
        return Optional.empty();
      }
      var bytes = new ByteArrayOutputStream();
      try (var stream = new GZIPOutputStream(bytes)) {
        stream.write(json);
      }
      return bytes.size() <= GZIP_BYTES
          ? Optional.of(encode(bytes.toByteArray()))
          : Optional.empty();
    }
  }

  private record Key(UUID world, NodeId node) {}

  /** 只认正式节点编码，历史元数据与编码不一致时拒绝暴露。 */
  static boolean owned(RailNode node, Predicate<String> authorized) {
    if (node.type() != NodeType.STATION
        && node.type() != NodeType.DEPOT
        && node.type() != NodeType.WAYPOINT) {
      return false;
    }
    return SignTextParser.parseWaypointLike(node.id().value(), node.type())
        .flatMap(def -> def.waypointMetadata())
        .filter(
            meta ->
                node.waypointMetadata()
                    .map(stored -> stored.operator().equalsIgnoreCase(meta.operator()))
                    .orElse(true))
        .map(meta -> authorized.test(meta.operator()))
        .orElse(false);
  }

  /** 匿名点按连通分量整体裁剪。至少有两个不同的已授权锚点，且所有出口均获授权时， 才包含中间道岔和自动闭塞点。不会沿跨公司支线泄露坐标或生成虚构捷径。 */
  static Set<NodeId> visible(RailGraph graph, Predicate<String> authorized) {
    Set<NodeId> allowed = new HashSet<>();
    Set<NodeId> anonymous = new HashSet<>();
    for (RailNode node : graph.nodes()) {
      if (node.type() == NodeType.SWITCHER || node.type() == NodeType.AUTO_BLOCK) {
        anonymous.add(node.id());
      } else if (owned(node, authorized)) {
        allowed.add(node.id());
      }
    }
    Set<NodeId> seen = new HashSet<>();
    for (NodeId root : anonymous) {
      if (!seen.add(root)) {
        continue;
      }
      List<NodeId> group = new ArrayList<>();
      Set<NodeId> exits = new HashSet<>();
      group.add(root);
      for (int i = 0; i < group.size(); i++) {
        NodeId id = group.get(i);
        for (RailEdge edge : graph.edgesFrom(id)) {
          NodeId next = edge.from().equals(id) ? edge.to() : edge.from();
          if (!anonymous.contains(next)) {
            exits.add(next);
          } else if (seen.add(next)) {
            group.add(next);
          }
        }
      }
      if (exits.size() >= 2 && allowed.containsAll(exits)) {
        allowed.addAll(group);
      }
    }
    return allowed;
  }

  /** 只有第一页扫描各世界。游标一次性消费，绑定原会话、范围和快照。 */
  EditorReply page(
      JsonObject query,
      Stamp stamp,
      RailGraphService service,
      StationDirectory.Snapshot directory,
      double defaultSpeed,
      List<PortalLink> portals,
      long now)
      throws IOException {
    boolean resume = query.has("cursor");
    if (resume) {
      fields(query, "scope", "cursor");
    } else {
      fields(query, "scope");
    }
    String scope = text(query, "scope");
    require(scope.equals("all") || scope.equals("managed"));
    boolean all = scope.equals("all");
    Optional<Transfer> previous = active;
    active = Optional.empty();
    if (!stamp.all() && (all || stamp.managed().isEmpty())) {
      return EditorReply.error("FORBIDDEN");
    }
    Transfer transfer;
    if (resume) {
      if (previous.isEmpty() || !previous.get().matches(stamp, scope, text(query, "cursor"), now)) {
        return EditorReply.error("STALE_CURSOR");
      }
      transfer = previous.get();
    } else {
      transfer = new Transfer(stamp, scope);
      var snapshots = service.snapshotAll();
      if (snapshots.isEmpty()) {
        return EditorReply.error("GRAPH_UNAVAILABLE");
      }
      Predicate<String> authorized =
          code ->
              directory
                  .uniqueOperator(code)
                  .filter(op -> stamp.managed().contains(op.companyId()))
                  .isPresent();
      Map<Key, Integer> indices = new HashMap<>();
      for (UUID world : snapshots.keySet().stream().sorted().toList()) {
        RailGraph graph = snapshots.get(world).graph();
        Set<NodeId> visible = all ? Set.of() : visible(graph, authorized);
        boolean stale = service.isServingRetainedStaleSnapshot(world);
        for (RailNode node : graph.nodes()) {
          if (!all && !visible.contains(node.id())) {
            continue;
          }
          if (transfer.size() >= MAX_ROWS) {
            return EditorReply.error("TOO_LARGE");
          }
          var pos = node.worldPosition();
          indices.put(new Key(world, node.id()), transfer.nodes.size());
          transfer.nodes.add(
              new Point(
                  world,
                  node.id().value(),
                  node.type(),
                  pos.getX(),
                  pos.getY(),
                  pos.getZ(),
                  stale,
                  // Gson 在序列化边界省略缺失的站名。仅为可见站台取名，绑定到其他公司的站点不得越权。
                  Optional.of(node)
                      .filter(n -> n.type() == NodeType.STATION)
                      .flatMap(n -> directory.stationOfNode(n.id().value()))
                      .filter(entry -> all || stamp.managed().contains(entry.companyId()))
                      .map(StationDirectory.StationEntry::name)
                      .filter(name -> !name.isBlank())
                      .orElse(null)));
        }
        RailGraph effective =
            new EdgeOverrideRailGraph(graph, service.edgeOverrides(world), transfer.at);
        for (RailEdge edge : graph.edges()) {
          Integer from = indices.get(new Key(world, edge.from()));
          Integer to = indices.get(new Key(world, edge.to()));
          if (from == null || to == null) {
            continue;
          }
          if (transfer.size() >= MAX_ROWS) {
            return EditorReply.error("TOO_LARGE");
          }
          double speed =
              service.effectiveSpeedLimitBlocksPerSecond(world, edge, transfer.at, defaultSpeed);
          double base = edge.baseSpeedLimit();
          transfer.edges.add(
              new Segment(
                  from,
                  to,
                  edge.lengthBlocks(),
                  Double.isFinite(base) && base > 0 ? base : 0,
                  speed,
                  edge.bidirectional(),
                  effective.isBlocked(edge.id()),
                  false));
        }
      }
      if (all) {
        for (var link : portals) {
          Integer from = indices.get(new Key(link.fromWorld(), link.fromNode()));
          Integer to = indices.get(new Key(link.toWorld(), link.toNode()));
          if (from != null && to != null) {
            transfer.edges.add(new Segment(from, to, 1, 0, defaultSpeed, false, false, true));
          }
        }
      }
      if (transfer.size() > MAX_ROWS) {
        return EditorReply.error("TOO_LARGE");
      }
    }
    EditorReply result = transfer.next(now);
    if (result.body().has("nextCursor")) {
      active = Optional.of(transfer);
    }
    return result;
  }

  private static final class Transfer {
    final Stamp stamp;
    final String scope;
    final String version = UUID.randomUUID().toString();
    final Instant at = Instant.now();
    final List<Point> nodes = new ArrayList<>();
    final List<Segment> edges = new ArrayList<>();
    int offset;
    long last;
    String cursor = "";

    Transfer(Stamp stamp, String scope) {
      this.stamp = stamp;
      this.scope = scope;
    }

    boolean matches(Stamp current, String requested, String token, long now) {
      return stamp.equals(current)
          && scope.equals(requested)
          && cursor.equals(token)
          && now - last < TimeUnit.SECONDS.toNanos(60);
    }

    int size() {
      return nodes.size() + edges.size();
    }

    /** 节点先于边，端点使用全局下标。异常长或难压缩的分页对半缩小，成功后才推进游标。 */
    EditorReply next(long now) throws IOException {
      JsonObject body = new JsonObject();
      body.addProperty("version", version);
      body.addProperty("scope", scope);
      body.addProperty("capturedAt", at.getEpochSecond());
      body.addProperty("offset", offset);
      body.addProperty("totalNodes", nodes.size());
      body.addProperty("totalEdges", edges.size());
      int count = Math.min(PAGE_ROWS, size() - offset);
      while (true) {
        int end = offset + count;
        int split = nodes.size();
        var page =
            new Items(
                nodes.subList(Math.min(offset, split), Math.min(end, split)),
                edges.subList(Math.max(0, offset - split), Math.max(0, end - split)));
        var data = page.gzip();
        if (data.isPresent()) {
          body.addProperty("gzip", data.get());
          offset = end;
          break;
        }
        if (count <= 1) {
          return EditorReply.error("TOO_LARGE");
        }
        count /= 2;
      }
      if (offset < size()) {
        last = now;
        cursor = UUID.randomUUID().toString();
        body.addProperty("nextCursor", cursor);
      }
      return new EditorReply("graph.data", body);
    }
  }
}
