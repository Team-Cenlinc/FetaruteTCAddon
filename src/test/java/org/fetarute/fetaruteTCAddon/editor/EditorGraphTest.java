package org.fetarute.fetaruteTCAddon.editor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.zip.GZIPInputStream;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.company.api.StationDirectory;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.*;
import org.fetarute.fetaruteTCAddon.dispatcher.node.*;
import org.junit.jupiter.api.Test;

/** 公司的子图必须保留内部匿名连接，不能通过共同的道岔越过授权边界。 */
class EditorGraphTest {
  private final Map<NodeId, RailNode> points = new HashMap<>();
  private final Map<EdgeId, RailEdge> edges = new HashMap<>();

  private NodeId node(String id, NodeType type) {
    NodeId key = NodeId.of(id);
    points.put(
        key,
        new SignRailNode(key, type, new Vector(5, 20, 40), Optional.empty(), Optional.empty()));
    return key;
  }

  private void connect(NodeId from, NodeId to) {
    var key = EdgeId.undirected(from, to);
    edges.put(key, new RailEdge(key, from, to, 8, 12, true, Optional.empty()));
  }

  private RailGraph graph() {
    return new SimpleRailGraph(points, edges, Set.of());
  }

  @Test
  void excludesSharedJunctionsUnknownDestinationsAndAmbiguousOperators() {
    var a = node("OP:S:A:1", NodeType.STATION);
    var b = node("OP:D:B:1", NodeType.DEPOT);
    var other = node("OTHER:S:X:1", NodeType.STATION);
    var sw = node("SWITCHER:test:5:6:7", NodeType.SWITCHER);
    var auto = node("AUTO:test:8:9:10", NodeType.AUTO_BLOCK);
    node("OP:S:fake:1", NodeType.DESTINATION);
    connect(a, sw);
    connect(sw, auto);
    connect(auto, b);
    assertEquals(Set.of(a, b, sw, auto), EditorGraph.visible(graph(), "OP"::equals));
    connect(sw, other);
    assertEquals(Set.of(a, b), EditorGraph.visible(graph(), "OP"::equals));
    assertTrue(EditorGraph.visible(graph(), op -> false).isEmpty());
  }

  /** 用标准解压器核对线上字段和两层预算，密文外不提供重复的未压缩条目。 */
  private static JsonObject items(JsonObject body) throws IOException {
    assertFalse(body.has("nodes") || body.has("edges"));
    byte[] raw = EditorJson.decode(body.get("gzip").getAsString(), 90 * 1024);
    try (var in = new GZIPInputStream(new ByteArrayInputStream(raw))) {
      byte[] decoded = in.readAllBytes();
      assertTrue(decoded.length <= 512 * 1024);
      var result =
          JsonParser.parseString(new String(decoded, StandardCharsets.UTF_8)).getAsJsonObject();
      assertEquals(Set.of("nodes", "edges"), result.keySet());
      return result;
    }
  }

  @Test
  void sendsNodesAndEdgesTogetherAndHandlesEmptyCompany() throws IOException {
    var service = mock(RailGraphService.class);
    var directory = mock(StationDirectory.Snapshot.class);
    var world = UUID.randomUUID();
    var first = node("OP:S:A:1", NodeType.STATION);
    var second = node("OP:S:B:1", NodeType.STATION);
    connect(first, second);
    when(service.snapshotAll())
        .thenReturn(Map.of(world, new RailGraphService.RailGraphSnapshot(graph(), Instant.EPOCH)));
    when(service.effectiveSpeedLimitBlocksPerSecond(
            eq(world), any(RailEdge.class), any(Instant.class), anyDouble()))
        .thenReturn(12.0);
    var query = new JsonObject();
    query.addProperty("scope", "all");
    var graph = new EditorGraph();
    var stamp = new EditorGraph.Stamp(1, 1, 1, Set.of(UUID.randomUUID()), true);
    var data = graph.page(query, stamp, service, directory, 5, List.of(), 0).body();
    assertFalse(data.has("nextCursor"));
    var decoded = items(data);
    assertEquals(2, decoded.getAsJsonArray("nodes").size());
    assertEquals(1, decoded.getAsJsonArray("edges").size());
    query.addProperty("scope", "managed");
    var empty = graph.page(query, stamp, service, directory, 5, List.of(), 1).body();
    assertFalse(empty.has("nextCursor"));
    assertTrue(items(empty).getAsJsonArray("nodes").isEmpty());
    assertTrue(items(empty).getAsJsonArray("edges").isEmpty());
  }

  @Test
  void pagingBindsAccessVersionAndSession() throws IOException {
    var service = mock(RailGraphService.class);
    var directory = mock(StationDirectory.Snapshot.class);
    var world = UUID.randomUUID();
    for (int i = 0; i < 2050; i++) {
      node("OP:A:B:1:" + i, NodeType.WAYPOINT);
    }
    when(service.snapshotAll())
        .thenReturn(Map.of(world, new RailGraphService.RailGraphSnapshot(graph(), Instant.EPOCH)));
    var graph = new EditorGraph();
    var query = new JsonObject();
    query.addProperty("scope", "all");
    var stamp = new EditorGraph.Stamp(1, 1, 1, Set.of(), true);
    var denied = new EditorGraph.Stamp(1, 1, 1, Set.of(), false);
    assertEquals(
        "FORBIDDEN",
        graph
            .page(query, denied, service, directory, 5, List.of(), 0)
            .body()
            .get("code")
            .getAsString());
    var first = graph.page(query, stamp, service, directory, 5, List.of(), 0).body();
    assertEquals(2050, first.get("totalNodes").getAsInt());
    query.add("cursor", first.get("nextCursor"));
    assertEquals(
        "error", new EditorGraph().page(query, stamp, service, directory, 5, List.of(), 1).type());
    var last = graph.page(query, stamp, service, directory, 5, List.of(), 1).body();
    assertEquals(first.get("version"), last.get("version"));
    assertEquals(
        2050,
        items(first).getAsJsonArray("nodes").size() + items(last).getAsJsonArray("nodes").size());
    assertFalse(last.has("nextCursor"));
    assertEquals("error", graph.page(query, stamp, service, directory, 5, List.of(), 2).type());
    query.remove("cursor");
    query.add(
        "cursor",
        graph.page(query, stamp, service, directory, 5, List.of(), 3).body().get("nextCursor"));
    assertEquals(
        "FORBIDDEN",
        graph
            .page(query, denied, service, directory, 5, List.of(), 4)
            .body()
            .get("code")
            .getAsString());
    assertEquals("error", graph.page(query, stamp, service, directory, 5, List.of(), 5).type());
    query.remove("cursor");
    query.add(
        "cursor",
        graph.page(query, stamp, service, directory, 5, List.of(), 6).body().get("nextCursor"));
    var next = new EditorGraph.Stamp(2, 1, 1, Set.of(), true);
    assertEquals(
        "STALE_CURSOR",
        graph
            .page(query, next, service, directory, 5, List.of(), 4)
            .body()
            .get("code")
            .getAsString());
  }
}
