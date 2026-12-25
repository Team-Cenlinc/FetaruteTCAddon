package org.fetarute.fetaruteTCAddon.storage;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.api.OperatorRenameService;
import org.fetarute.fetaruteTCAddon.company.model.Line;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.company.model.RoutePatternType;
import org.fetarute.fetaruteTCAddon.company.repository.OperatorRepository.DuplicateCodeException;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailComponentCautionRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeOverrideRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignTextParser;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 使用真实 SQLite 仓库验证改码、重码拒绝、预览与提交间的竞争以及回滚。 */
class OperatorRenameServiceTest {
  private final UUID world = UUID.randomUUID();

  private RailNodeRecord station(String id, int x) {
    return sign(id, x, NodeType.STATION);
  }

  private RailNodeRecord sign(String id, int x, NodeType type) {
    var d = SignTextParser.parseWaypointLike(id, type).orElseThrow();
    return new RailNodeRecord(
        world,
        d.nodeId(),
        d.nodeType(),
        x,
        10,
        20,
        d.trainCartsDestination(),
        d.waypointMetadata(),
        Optional.of("BOTH"));
  }

  @Test
  void throughRoutesAndOverridesAreAtomic(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var p = db.provider();
      var a = db.operator(db.company("A"), "OLD", null);
      var b = db.operator(db.company("B"), "OLD2", null);
      var service = new OperatorRenameService(p);
      assertThrows(DuplicateCodeException.class, () -> service.preview(a.id(), "old2"));
      assertThrows(IllegalArgumentException.class, () -> service.preview(a.id(), "O:P"));
      var l = db.line(a, "L", "L", null);
      p.lines()
          .save(
              new Line(
                  l.id(),
                  l.code(),
                  l.operatorId(),
                  l.name(),
                  l.secondaryName(),
                  l.serviceType(),
                  l.color(),
                  l.status(),
                  l.spawnFreqBaselineSec(),
                  Map.of(
                      "spawn_depots",
                      List.of(Map.of("node", "OLD:D:A:2", "enabled", false, "weight", 2)),
                      "memo",
                      "OLD:D:A:1"),
                  l.createdAt(),
                  l.updatedAt()));
      var route =
          db.route(
              db.line(b, "L", "B", null),
              "R",
              RoutePatternType.LOCAL,
              RouteOperationType.OPERATION);
      db.stops(
          route,
          new String[] {"STOP", "OLD:S:X:1", "CHANGE:old:L\r\nDYNAMIC:OLD:S:X:[1:3]\n备注 OLD:S:X:1"},
          new String[] {"PASS", "OLD:X:Y:1:00", "CRET OLD:D:A:1\nDSTY:DYNAMIC:OLD:D:A:[1:2]"},
          new String[] {"STOP", "OLD2:S:X:1", "CHANGE:OLD2:L"});
      var old = station("OLD:S:X:1", 1);
      p.railNodes().upsert(old);
      var other = NodeId.of("OTHER:S:Y:1");
      p.railEdgeOverrides()
          .upsert(
              new RailEdgeOverrideRecord(
                  world,
                  EdgeId.undirected(old.nodeId(), other),
                  OptionalDouble.empty(),
                  OptionalDouble.empty(),
                  Optional.empty(),
                  true,
                  Optional.empty(),
                  Instant.now()));
      var plan = service.preview(a.id(), "NEW");
      assertTrue(plan.crossCompany());
      assertFalse(plan.canApply(false));
      assertEquals(2, plan.stops().size());
      assertThrows(StorageException.class, () -> service.commit(plan, false, () -> fail("不应写牌")));
      assertThrows(
          StorageException.class,
          () ->
              service.commit(
                  plan,
                  true,
                  () -> {
                    throw new IllegalStateException("拒绝写牌");
                  }));
      assertEquals(plan, service.preview(a.id(), "NEW"));
      assertEquals(List.of(old), p.railNodes().listAll());
      service.commit(plan, true, () -> {});
      assertEquals(
          a.id(), p.operators().findByCompanyAndCode(a.companyId(), "new").orElseThrow().id());
      assertEquals(List.of(station("NEW:S:X:1", 1)), p.railNodes().listAll());
      assertTrue(
          p.railEdgeOverrides()
              .findByEdge(world, EdgeId.undirected(NodeId.of("NEW:S:X:1"), other))
              .orElseThrow()
              .blockedManual());
      var stops = p.routeStops().listByRoute(route.id());
      assertEquals("NEW:S:X:1", stops.get(0).waypointNodeId().orElseThrow());
      assertEquals(
          "CHANGE:NEW:L\r\nDYNAMIC:NEW:S:X:[1:3]\n备注 OLD:S:X:1",
          stops.get(0).notes().orElseThrow());
      assertEquals("NEW:X:Y:1:00", stops.get(1).waypointNodeId().orElseThrow());
      assertEquals(
          "CRET NEW:D:A:1\nDSTY:DYNAMIC:NEW:D:A:[1:2]", stops.get(1).notes().orElseThrow());
      assertEquals("OLD2:S:X:1", stops.get(2).waypointNodeId().orElseThrow());
      var metadata = p.lines().findById(l.id()).orElseThrow().metadata();
      assertEquals("OLD:D:A:1", metadata.get("memo"));
      assertTrue(metadata.get("spawn_depots").toString().contains("NEW:D:A:2"));
      assertTrue(metadata.get("spawn_depots").toString().contains("false"));
    }
  }

  /** 相同首段的牌子无需登记运营商或车站，改码也不受车站记录、交路经营者或区间端点影响。 */
  @Test
  void onlyNodePrefixDeterminesSignChanges(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var a = db.operator(db.company("A"), "OLD", null);
      var b = db.operator(db.company("B"), "B", null);
      db.station(b, "X", "X");
      var rb =
          db.route(
              db.line(b, "B", "B", null),
              "RB",
              RoutePatternType.LOCAL,
              RouteOperationType.OPERATION);
      var p = db.provider();
      var nodes = p.railNodes();
      var keep = sign("OLD2:X:Y:1:01", 1, NodeType.WAYPOINT);
      var move = sign("old:X:Y:1:02", 2, NodeType.WAYPOINT);
      nodes.upsert(keep);
      nodes.upsert(move);
      nodes.upsert(station("OLD:S:X:1", 3));
      nodes.upsert(sign("OLD:D:H:1", 4, NodeType.DEPOT));
      nodes.upsert(sign("OLD:D:H:2:03", 5, NodeType.WAYPOINT));
      db.stops(rb, new String[] {"PASS", move.nodeId().value(), "DSTY:DYNAMIC:OLD:D:H:[1:2]"});
      var service = new OperatorRenameService(p);
      var plan = service.preview(a.id(), "NEW");
      assertEquals(4, plan.nodes().size());
      assertFalse(plan.canApply(false));
      service.commit(plan, true, () -> {});
      var sb = p.routeStops().listByRoute(rb.id()).get(0);
      assertEquals("NEW:X:Y:1:02", sb.waypointNodeId().orElseThrow());
      assertEquals("DSTY:DYNAMIC:NEW:D:H:[1:2]", sb.notes().orElseThrow());
      assertEquals(
          Set.of(
              keep,
              station("NEW:S:X:1", 3),
              sign("NEW:X:Y:1:02", 2, NodeType.WAYPOINT),
              sign("NEW:D:H:1", 4, NodeType.DEPOT),
              sign("NEW:D:H:2:03", 5, NodeType.WAYPOINT)),
          Set.copyOf(nodes.listAll()));
    }
  }

  /** 预览后即使外部写入造成重码且本站有明确的主数据，也不得按公司选一部分牌子迁移。 */
  @Test
  void ambiguityBlocksPreviewAndStaleConfirmation(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.openLegacy(dir)) {
      var a = db.legacyOperator(db.company("A"), "OLD");
      db.station(a, "X", "X");
      var node = station("OLD:S:X:1", 1);
      var p = db.provider();
      p.railNodes().upsert(node);
      var service = new OperatorRenameService(p);
      var before = service.preview(a.id(), "NEW");
      db.legacyOperator(db.company("B"), "old");
      assertThrows(
          OperatorRenameService.AmbiguousSourceException.class,
          () -> service.preview(a.id(), "NEW"));
      assertThrows(StorageException.class, () -> service.commit(before, true, () -> fail("不应写牌")));
      assertEquals(List.of(node), p.railNodes().listAll());
      assertEquals("OLD", p.operators().findById(a.id()).orElseThrow().code());
    }
  }

  @Test
  void ownerPreviewInvalidatedByNewThroughRouteOrCollision(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var a = db.operator(db.company("A"), "OLD", null);
      var service = new OperatorRenameService(db.provider());
      db.provider().railNodes().upsert(station("OLD:S:X:1", 1));
      var plan = service.preview(a.id(), "NEW");
      assertTrue(plan.canApply(false));
      var b = db.operator(db.company("B"), "OP", null);
      var r =
          db.route(
              db.line(b, "X", "X", null),
              "R",
              RoutePatternType.LOCAL,
              RouteOperationType.OPERATION);
      db.stops(r, new String[] {"STOP", "OLD:S:X:1"});
      assertThrows(StorageException.class, () -> service.commit(plan, false, () -> fail("直通变化")));
      db.provider().railNodes().upsert(station("NEW:S:X:1", 2));
      assertFalse(service.preview(a.id(), "NEW").canApply(true));
    }
  }

  @Test
  void componentLimitFollowsNewMinimum(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var p = db.provider();
      var op = db.operator(db.company("A"), "AAA", null);
      var first = station("AAA:S:X:1", 1);
      var other = station("BBB:S:Y:1", 2);
      p.railNodes().upsert(first);
      p.railNodes().upsert(other);
      p.railEdges()
          .replaceWorld(
              world,
              List.of(
                  new RailEdgeRecord(
                      world, EdgeId.undirected(first.nodeId(), other.nodeId()), 8, 4, true)));
      p.railComponentCautions()
          .upsert(new RailComponentCautionRecord(world, first.nodeId().value(), 2, Instant.now()));
      var service = new OperatorRenameService(p);
      var plan = service.preview(op.id(), "ZZZ");
      assertEquals(1, plan.cautions().size());
      service.commit(plan, false, () -> {});
      assertTrue(p.railComponentCautions().find(world, "AAA:S:X:1").isEmpty());
      assertEquals(
          2,
          p.railComponentCautions()
              .find(world, "BBB:S:Y:1")
              .orElseThrow()
              .cautionSpeedBlocksPerSecond());
    }
  }
}
