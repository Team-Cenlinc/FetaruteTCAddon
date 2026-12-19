package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.testConfigView;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPathFinder;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.TagStore;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainConfigResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspectPolicy;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.junit.jupiter.api.Test;

/**
 * 列车经过交路里没写的中间节点时，“当前节点”取车头实际经过的节点。
 *
 * <p>夹具取 OFL 的布局：OFL:2 → 2 道库线咽喉 → 扇形道岔 → 6 道咽喉 → 6 道库线。改轨后图里残留已拆除的旧道岔（比新道岔近），最短路走旧道岔，
 * 列车实际经过的是新道岔；若因此退回交路节点 OFL:2，身后保护会把 OFL:2 一直占着，停进 OFL:2 的后车与前车互卡。
 */
class RuntimeCurrentNodeAnchorTest {

  private static final NodeId OFL_2 = NodeId.of("SURC:S:OFL:2");
  private static final NodeId THROAT_2_004 = NodeId.of("SURC:D:OFL:2:004");
  private static final NodeId STALE_SWITCH = NodeId.of("SWITCHER:Towny:-419:74:2314");
  private static final NodeId NEW_SWITCH = NodeId.of("SWITCHER:Towny:-429:74:2310");
  private static final NodeId FAN_SWITCH = NodeId.of("SWITCHER:Towny:-427:74:2310");
  private static final NodeId THROAT_6_001 = NodeId.of("SURC:D:OFL:6:001");
  private static final NodeId DEPOT_6 = NodeId.of("SURC:D:OFL:6");
  private static final NodeId SPUR = NodeId.of("SURC:D:OFL:5");

  @Test
  void lastPassedOffTheShortestPathStillAnchorsWhenReachedWithoutReversal() {
    RailGraphPathFinder finder = new RailGraphPathFinder();
    SimpleRailGraph graph = graph();

    assertTrue(
        RuntimeDispatchService.passesThroughWithoutReversal(
            finder, graph, OFL_2, NEW_SWITCH, DEPOT_6));
    assertFalse(
        RuntimeDispatchService.passesThroughWithoutReversal(finder, graph, OFL_2, SPUR, DEPOT_6),
        "岔出去的尽头线要掉头才接得上，不算这一段");
  }

  @Test
  void currentNodeFollowsTheTrainPastAStaleShorterPath() throws Exception {
    assertEquals(NEW_SWITCH, currentNodeAfterPassing(NEW_SWITCH));
    assertEquals(OFL_2, currentNodeAfterPassing(SPUR), "掉头才接得上时退回交路节点");
  }

  private static NodeId currentNodeAfterPassing(NodeId lastPassed) throws Exception {
    String trainName = "SURC-MT-LO-1588";
    RouteDefinition route =
        new RouteDefinition(
            RouteId.of("SURC:MT:MT-1O_ShortD"), List.of(OFL_2, DEPOT_6), Optional.empty());
    RouteProgressRegistry progress = new RouteProgressRegistry();
    progress.initFromTags(
        trainName, new TagStore(trainName, "FTA_ROUTE_INDEX=0").properties(), route);
    progress.updateLastPassedGraphNode(trainName, lastPassed, Instant.now());
    ConfigManager configManager = mock(ConfigManager.class);
    when(configManager.current()).thenReturn(testConfigView(20, 20.0));
    RuntimeDispatchService service =
        new RuntimeDispatchService(
            new SimpleOccupancyManager(
                (routeId, resource) -> Duration.ZERO, SignalAspectPolicy.defaultPolicy()),
            mock(RailGraphService.class),
            mock(RouteDefinitionCache.class),
            progress,
            mock(SignNodeRegistry.class),
            new LayoverRegistry(),
            new DwellRegistry(),
            configManager,
            null,
            new TrainConfigResolver(),
            null);
    Method resolve =
        RuntimeDispatchService.class.getDeclaredMethod(
            "resolveEffectiveCurrentNodeForSignal",
            String.class,
            RouteDefinition.class,
            int.class,
            org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph.class);
    resolve.setAccessible(true);
    return (NodeId) resolve.invoke(service, trainName, route, 0, graph());
  }

  private static SimpleRailGraph graph() {
    Map<NodeId, RailNode> nodes = new LinkedHashMap<>();
    for (NodeId id :
        List.of(OFL_2, THROAT_2_004, THROAT_6_001, DEPOT_6, SPUR, STALE_SWITCH, NEW_SWITCH)) {
      nodes.put(id, node(id));
    }
    nodes.put(FAN_SWITCH, node(FAN_SWITCH));
    Map<EdgeId, RailEdge> edges = new LinkedHashMap<>();
    edge(edges, OFL_2, THROAT_2_004, 250);
    // 改轨前的旧道岔：图里残留、比新进路短
    edge(edges, THROAT_2_004, STALE_SWITCH, 42);
    edge(edges, STALE_SWITCH, THROAT_6_001, 21);
    // 实际轨道：2:004 → -429 → -427 → 6:001
    edge(edges, THROAT_2_004, NEW_SWITCH, 40);
    edge(edges, NEW_SWITCH, FAN_SWITCH, 1);
    edge(edges, FAN_SWITCH, THROAT_6_001, 30);
    edge(edges, FAN_SWITCH, SPUR, 45);
    edge(edges, THROAT_6_001, DEPOT_6, 17);
    return new SimpleRailGraph(nodes, edges, Set.of());
  }

  private static RailNode node(NodeId id) {
    NodeType type = id.value().startsWith("SWITCHER") ? NodeType.SWITCHER : NodeType.WAYPOINT;
    return new SignRailNode(id, type, new Vector(), Optional.empty(), Optional.empty());
  }

  private static void edge(Map<EdgeId, RailEdge> edges, NodeId from, NodeId to, int length) {
    EdgeId id = EdgeId.undirected(from, to);
    edges.put(id, new RailEdge(id, from, to, length, 8.0, true, Optional.empty()));
  }
}
