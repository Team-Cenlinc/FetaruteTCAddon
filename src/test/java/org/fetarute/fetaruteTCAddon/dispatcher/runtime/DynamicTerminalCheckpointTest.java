package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.properties.CartProperties;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.route.DynamicStopMatcher;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.junit.jupiter.api.Test;

class DynamicTerminalCheckpointTest {
  /** 只有实占完整、唯一且符合股道范围的车体才可核验动态终到。 */
  @Test
  void uniquePlatformRequiresUnambiguousPhysicalEvidence() {
    var spec = DynamicStopMatcher.parseDynamicSpec("DYNAMIC:SURC:PPK:[1:2]").orElseThrow();
    var graph = mock(RailGraph.class);
    var throat = new NodeId("SURC:S:PPK:2:01");
    var one = new NodeId("SURC:S:PPK:1");
    var two = new NodeId("SURC:S:PPK:2");
    var station = mock(RailNode.class);
    when(station.type()).thenReturn(NodeType.STATION);
    when(graph.findNode(one)).thenReturn(Optional.of(station));
    when(graph.findNode(two)).thenReturn(Optional.of(station));
    var first = EdgeId.undirected(one, throat);
    var second = EdgeId.undirected(two, throat);
    assertEquals(
        Optional.of(two),
        DynamicTerminalCheckpoint.uniqueStation(
            new LiveBodyReleaseFloor.Coverage(true, "", Set.of(second)), spec, graph));
    assertTrue(
        DynamicTerminalCheckpoint.uniqueStation(
                new LiveBodyReleaseFloor.Coverage(true, "", Set.of(first, second)), spec, graph)
            .isEmpty());
    assertTrue(
        DynamicTerminalCheckpoint.uniqueStation(
                new LiveBodyReleaseFloor.Coverage(false, "missing", Set.of(second)), spec, graph)
            .isEmpty());
  }

  /** 远端容量不足只可延后到紧邻固定停车站；其余错误、通过站、相邻动态站均保持原阻断。 */
  @Test
  void onlyAnIntermediateFixedStopCanDeferCapacityFailure() {
    var stop = Optional.of(waypoint(RouteStopPassType.STOP, Optional.empty()));
    var blocked = DynamicResolution.blocked("no-available-platform", OptionalInt.of(3));
    assertTrue(blocked.canApproachFixedStop(1, stop));
    assertFalse(blocked.canApproachFixedStop(2, stop));
    assertFalse(blocked.canApproachFixedStop(1, Optional.empty()));
    assertFalse(
        blocked.canApproachFixedStop(
            1, Optional.of(waypoint(RouteStopPassType.PASS, Optional.empty()))));
    assertFalse(
        blocked.canApproachFixedStop(
            1,
            Optional.of(waypoint(RouteStopPassType.STOP, Optional.of("DYNAMIC:SURC:PPK:[1:2]")))));
    assertFalse(
        DynamicResolution.blocked("materialized-platform-unavailable", OptionalInt.of(3))
            .canApproachFixedStop(1, stop));
  }

  private static RouteStop waypoint(RouteStopPassType pass, Optional<String> notes) {
    return new RouteStop(
        UUID.randomUUID(),
        2,
        Optional.empty(),
        Optional.of("SURC:S:RVS:2"),
        Optional.empty(),
        pass,
        notes);
  }

  /** 声明占位 1 道，实际终到 2 道。重启只在提交后采用实停股道，标记过期则保持扣停。 */
  @Test
  void terminalEvidenceIsScopedToTheActualArrival() {
    UUID routeId = UUID.randomUUID();
    var route =
        new RouteDefinition(
            RouteId.of("TEST"),
            List.of(new NodeId("SURC:S:RVS:1"), new NodeId("SURC:S:PPK:1")),
            Optional.empty());
    var node = new NodeId("SURC:S:PPK:2");
    var tags =
        new RuntimeDispatchTestFixtures.TagStore(
            "T", "FTA_ROUTE_ID=" + routeId, "FTA_ROUTE_INDEX=1", "FTA_ROUTE_UPDATED_AT=1000");
    var cart = mock(CartProperties.class);
    when(cart.getTags()).thenAnswer(inv -> Set.copyOf(tags.tags));
    when(tags.properties.iterator()).thenAnswer(inv -> List.of(cart).iterator());
    when(tags.properties.size()).thenReturn(1);
    var cache = mock(RouteDefinitionCache.class);
    when(cache.findStop(route.id(), 1))
        .thenReturn(
            Optional.of(
                new RouteStop(
                    routeId,
                    1,
                    Optional.empty(),
                    Optional.of(route.waypoints().getLast().value()),
                    Optional.empty(),
                    RouteStopPassType.TERMINATE,
                    Optional.of("DYNAMIC:SURC:PPK:[1:2]"))));
    var graph = mock(RailGraph.class);
    var station = mock(RailNode.class);
    when(station.type()).thenReturn(NodeType.STATION);
    when(graph.findNode(node)).thenReturn(Optional.of(station));
    var coverage =
        new LiveBodyReleaseFloor.Coverage(
            true, "", Set.of(EdgeId.undirected(node, new NodeId("SURC:S:PPK:2:01"))));
    var progress = new RouteProgressRegistry();
    var previous = progress.initFromTags("T", tags.properties, route);
    Instant now = Instant.ofEpochMilli(2000);
    var legacy = mock(RuntimeTrainHandle.class);
    when(legacy.properties()).thenReturn(tags.properties);
    when(tags.properties.getDestination()).thenReturn("");
    when(station.worldPosition()).thenReturn(new org.bukkit.util.Vector(-583, 63, 603));
    tags.tags.addAll(
        Set.of("FTA_RUN_ID=car", "FTA_TRAIN_UID=car", "FTA_RUN_AT=500", "FTA_TRAIN_NAME=T"));
    var actual =
        Set.of(
            new org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell(
                -583, 65, 603));
    assertTrue(
        DynamicTerminalCheckpoint.verify(
                previous, route, tags.properties, cache, graph, coverage, now, legacy, Set.of())
            .isEmpty());
    when(legacy.isMoving()).thenReturn(true);
    assertTrue(
        DynamicTerminalCheckpoint.verify(
                previous, route, tags.properties, cache, graph, coverage, now, legacy, actual)
            .isEmpty());
    when(legacy.isMoving()).thenReturn(false);
    var recovery =
        DynamicTerminalCheckpoint.verify(
                previous, route, tags.properties, cache, graph, coverage, now, legacy, actual)
            .orElseThrow();
    assertFalse(tags.tags.stream().anyMatch(tag -> tag.startsWith("FTA_TERM_PLATFORM=")));
    recovery.restore(new RouteProgressRegistry(), now, ignored -> {});
    assertTrue(tags.tags.contains("FTA_TERM_PLATFORM=1000@SURC:S:PPK:2"));
    var staged =
        DynamicTerminalCheckpoint.verify(
                previous,
                route,
                tags.properties,
                cache,
                graph,
                coverage,
                now,
                mock(RuntimeTrainHandle.class),
                Set.of())
            .orElseThrow();
    assertTrue(progress.arrivalNodeAt("T", 1).isEmpty());
    staged.restore(progress, now, message -> {});
    assertEquals(Optional.of(node), progress.arrivalNodeAt("T", 1));
    DynamicTerminalCheckpoint.save(tags.properties, node, Instant.ofEpochMilli(999));
    assertTrue(
        DynamicTerminalCheckpoint.verify(
                previous,
                route,
                tags.properties,
                cache,
                graph,
                coverage,
                now,
                mock(RuntimeTrainHandle.class),
                Set.of())
            .isEmpty());
  }
}
