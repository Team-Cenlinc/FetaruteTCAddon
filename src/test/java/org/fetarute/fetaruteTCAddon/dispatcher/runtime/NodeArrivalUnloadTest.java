package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.testConfigView;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingCoverage;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.FakeTrain;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.TagStore;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainConfigResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspectPolicy;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.junit.jupiter.api.Test;

/** 列车要卸载时排着的牌子事件当场处理：TrainCarts 认为这些牌子已经激活过，重新加载后不再发事件。 */
class NodeArrivalUnloadTest {

  private static final NodeId A = NodeId.of("OP:S:AAA:1");
  private static final NodeId B = NodeId.of("OP:S:BBB:1");

  @Test
  void unloadingATrainHandlesItsQueuedSignEvents() {
    UUID worldId = UUID.randomUUID();
    RouteDefinition route = new RouteDefinition(RouteId.of("r"), List.of(A, B), Optional.empty());
    RailEdge edge = new RailEdge(EdgeId.undirected(A, B), A, B, 10, -1.0, true, Optional.empty());
    RailGraph graph =
        new SimpleRailGraph(
            Map.of(A, new RailNodeTest(A), B, new RailNodeTest(B)),
            Map.of(edge.id(), edge),
            Set.of(),
            RailInterlockingState.fromSnapshot(
                worldId, Set.of(edge.id()), new RailInterlockingCoverage(1, 1, true), Map.of()));
    ConfigManager configManager = mock(ConfigManager.class);
    when(configManager.current()).thenReturn(testConfigView(20, 20.0));
    RailGraphService graphs = mock(RailGraphService.class);
    when(graphs.getSnapshot(worldId))
        .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(graph, Instant.now())));
    when(graphs.effectiveSpeedLimitBlocksPerSecond(any(), any(), any(), anyDouble(), anyDouble()))
        .thenReturn(1000.0);
    RouteDefinitionCache routes = mock(RouteDefinitionCache.class);
    when(routes.findByCodes("op", "l1", "r1")).thenReturn(Optional.of(route));
    RuntimeDispatchService service =
        new RuntimeDispatchService(
            new SimpleOccupancyManager(
                (routeId, resource) -> Duration.ZERO, SignalAspectPolicy.defaultPolicy()),
            graphs,
            routes,
            new RouteProgressRegistry(),
            mock(SignNodeRegistry.class),
            mock(LayoverRegistry.class),
            new DwellRegistry(),
            configManager,
            null,
            new TrainConfigResolver(),
            line -> {});
    FakeTrain train =
        new FakeTrain(
            worldId,
            new TagStore(
                    "t1",
                    "FTA_OPERATOR_CODE=op",
                    "FTA_LINE_CODE=l1",
                    "FTA_ROUTE_CODE=r1",
                    "FTA_ROUTE_INDEX=0")
                .properties(),
            false);
    assertTrue(service.rebuildOccupancySnapshot(List.of(train)));
    NodeArrivalWait wait =
        new NodeArrivalWait(
            new NodeArrivalWait.TrainWatch() {
              @Override
              public OptionalDouble headToNode(SignActionEvent ignored) {
                return OptionalDouble.of(141.0);
              }

              @Override
              public Object train(SignActionEvent ignored) {
                return train.physicalRuntimeIdentity();
              }

              @Override
              public boolean gone(SignActionEvent ignored) {
                return false;
              }

              @Override
              public boolean moving(SignActionEvent ignored) {
                return true;
              }

              @Override
              public double speedLimit(SignActionEvent ignored) {
                return 0.4;
              }

              @Override
              public String label(SignActionEvent ignored) {
                return "t1";
              }
            },
            task -> true,
            line -> {},
            (line, ex) -> {});
    service.useNodeArrivalWait(wait);
    List<String> handled = new ArrayList<>();
    assertTrue(wait.deferUntilArrived(mock(SignActionEvent.class), () -> handled.add("station")));

    service.handleTrainUnloaded(train);

    assertEquals(List.of("station"), handled);
  }
}
