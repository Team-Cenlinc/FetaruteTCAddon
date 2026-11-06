package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.testConfigView;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import com.bergerkiller.bukkit.tc.signactions.SignActionType;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingCoverage;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.FakeTrain;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.TagStore;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainConfigResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspectPolicy;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** TCC 牌子提前半条连接触发：回库销毁、路点停站要等车头到节点，普通经过照旧。 */
class ActsOnTheNodeTest {

  private static final NodeId A = NodeId.of("OP:S:AAA:1");
  private static final NodeId WAY = NodeId.of("OP:WP:WAY:1");
  private static final NodeId DEPOT = NodeId.of("OP:D:DEP:1");
  private static final String TRAIN = "t1";

  private final UUID worldId = UUID.randomUUID();
  private final RouteDefinition route =
      new RouteDefinition(RouteId.of("r"), List.of(A, WAY), Optional.empty());
  private final RouteDefinitionCache routeDefinitions = mock(RouteDefinitionCache.class);
  private final RouteProgressRegistry progress = new RouteProgressRegistry();
  private final SignActionEvent event = mock(SignActionEvent.class);
  private final List<BooleanSupplier> tasks = new ArrayList<>();
  private OptionalDouble left = OptionalDouble.of(141.0);
  private RuntimeDispatchService service;
  private FakeTrain train;

  @BeforeEach
  void setUp() {
    ConfigManager configManager = mock(ConfigManager.class);
    when(configManager.current()).thenReturn(testConfigView(20, 20.0));
    RailGraphService graphs = mock(RailGraphService.class);
    when(graphs.getSnapshot(worldId))
        .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(graph(), Instant.now())));
    when(graphs.effectiveSpeedLimitBlocksPerSecond(any(), any(), any(), anyDouble(), anyDouble()))
        .thenReturn(1000.0);
    when(routeDefinitions.findByCodes("op", "l1", "r1")).thenReturn(Optional.of(route));
    service =
        new RuntimeDispatchService(
            new SimpleOccupancyManager(
                (routeId, resource) -> Duration.ZERO, SignalAspectPolicy.defaultPolicy()),
            graphs,
            routeDefinitions,
            progress,
            mock(SignNodeRegistry.class),
            mock(LayoverRegistry.class),
            new DwellRegistry(),
            configManager,
            null,
            new TrainConfigResolver(),
            line -> {});
    service.useNodeArrivalWait(
        new NodeArrivalWait(
            new NodeArrivalWait.TrainWatch() {
              @Override
              public OptionalDouble headToNode(SignActionEvent ignored) {
                return left;
              }

              @Override
              public boolean gone(SignActionEvent ignored) {
                return false;
              }

              @Override
              public boolean moving(SignActionEvent ignored) {
                return true;
              }
            },
            task -> {
              tasks.add(task);
              return true;
            }));
    train =
        new FakeTrain(
            worldId,
            new TagStore(
                    TRAIN,
                    "FTA_OPERATOR_CODE=op",
                    "FTA_LINE_CODE=l1",
                    "FTA_ROUTE_CODE=r1",
                    "FTA_ROUTE_INDEX=0")
                .properties(),
            false);
    assertTrue(service.rebuildOccupancySnapshot(List.of(train)));

    when(event.getAction()).thenReturn(SignActionType.GROUP_ENTER);
  }

  private RailGraph graph() {
    RailEdge edge =
        new RailEdge(EdgeId.undirected(A, WAY), A, WAY, 10, -1.0, true, Optional.empty());
    return new SimpleRailGraph(
        Map.of(A, new RailNodeTest(A), WAY, new RailNodeTest(WAY)),
        Map.of(edge.id(), edge),
        Set.of(),
        RailInterlockingState.fromSnapshot(
            worldId, Set.of(edge.id()), new RailInterlockingCoverage(1, 1, true), Map.of()));
  }

  private static RouteStop stop(int sequence, RouteStopPassType type, String notes) {
    return new RouteStop(
        UUID.randomUUID(),
        sequence,
        Optional.empty(),
        Optional.empty(),
        Optional.of(20),
        type,
        Optional.ofNullable(notes));
  }

  private static SignNodeDefinition definition(NodeId node, NodeType type) {
    return new SignNodeDefinition(node, type, Optional.empty(), Optional.empty());
  }

  @Test
  void aDepotReturnIsDestroyedOnlyWhenTheHeadReachesTheNode() {
    when(routeDefinitions.listStops(route.id()))
        .thenReturn(List.of(stop(1, RouteStopPassType.PASS, "DSTY " + DEPOT.value())));
    SignNodeDefinition depot = definition(DEPOT, NodeType.DEPOT);

    service.handleProgressTrigger(train, event, depot);

    assertEquals(0, train.destroyCalls, "牌子触发时车头还差半条连接");
    assertEquals(1, tasks.size());

    service.handleProgressTrigger(train, event, depot);
    assertEquals(1, tasks.size(), "车头事件紧跟编组事件来，不重复排");

    assertFalse(tasks.get(0).getAsBoolean());
    assertEquals(0, train.destroyCalls);

    left = OptionalDouble.of(0.0);
    assertTrue(tasks.get(0).getAsBoolean());
    assertEquals(1, train.destroyCalls);
  }

  /** 普通牌子：等待器说不用等，当场销毁，与从前一样。 */
  @Test
  void aRealDepotSignDestroysRightAway() {
    left = OptionalDouble.empty();
    when(routeDefinitions.listStops(route.id()))
        .thenReturn(List.of(stop(1, RouteStopPassType.PASS, "DSTY " + DEPOT.value())));

    service.handleProgressTrigger(train, event, definition(DEPOT, NodeType.DEPOT));

    assertEquals(1, train.destroyCalls);
    assertTrue(tasks.isEmpty());
  }

  @Test
  void aWaypointStopWaitsForTheHeadBeforeRecordingTheArrival() {
    when(routeDefinitions.findStop(route.id(), 1))
        .thenReturn(Optional.of(stop(1, RouteStopPassType.STOP, null)));
    SignNodeDefinition waypoint = definition(WAY, NodeType.WAYPOINT);

    service.handleProgressTrigger(train, event, waypoint);

    assertEquals(1, tasks.size());
    assertTrue(
        progress.get(TRAIN).filter(entry -> entry.currentIndex() == 1).isEmpty(), "车头没到节点，进度不能先走");

    left = OptionalDouble.of(0.0);
    assertTrue(tasks.get(0).getAsBoolean());

    assertTrue(progress.get(TRAIN).filter(entry -> entry.currentIndex() == 1).isPresent());
  }

  /** 路点停站的车头事件只记经过：同样等车头到了再记。 */
  @Test
  void aWaypointStopRecordsThePassOnlyWhenTheHeadArrives() {
    when(routeDefinitions.findStop(route.id(), 1))
        .thenReturn(Optional.of(stop(1, RouteStopPassType.STOP, null)));
    progress.initFromTags(TRAIN, train.properties(), route);

    service.handleWaypointMemberEnter(train, event, definition(WAY, NodeType.WAYPOINT));

    assertEquals(1, tasks.size());
    assertTrue(progress.lastPassedGraphNode(TRAIN).filter(WAY::equals).isEmpty());

    left = OptionalDouble.of(0.0);
    assertTrue(tasks.get(0).getAsBoolean());

    assertEquals(Optional.of(WAY), progress.lastPassedGraphNode(TRAIN));
  }

  /** 普通经过不等：闭塞和进度还是牌子触发时就走。 */
  @Test
  void aPassingWaypointDoesNotWait() {
    when(routeDefinitions.findStop(route.id(), 1))
        .thenReturn(Optional.of(stop(1, RouteStopPassType.PASS, null)));

    service.handleWaypointMemberEnter(train, event, definition(WAY, NodeType.WAYPOINT));

    assertTrue(tasks.isEmpty());
  }
}
