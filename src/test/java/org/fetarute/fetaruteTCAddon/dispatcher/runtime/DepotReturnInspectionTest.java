package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.graphWithSingleEdge;
import static org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.mockOccupancyManager;
import static org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.testConfigView;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.signactions.SignActionType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.FakeTrain;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.TagStore;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainConfigResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.junit.jupiter.api.Test;

class DepotReturnInspectionTest {
  /** 真实进库事件才可发单。检查结束仍由信号周期走原 DSTY，移除前不得释放占用。 */
  @Test
  void returnInspectionHoldsOnlyUntilTheJobEnds() {
    checkArrival(RouteOperationType.RETURN, 30.55, false, true);
  }

  @Test
  void neverHoldsPassengerServiceOccupiedOrOversizedTrains() {
    checkArrival(RouteOperationType.OPERATION, 30.55, false, false);
    checkArrival(RouteOperationType.RETURN, 30.55, true, false);
    checkArrival(RouteOperationType.RETURN, 35, false, false);
  }

  private void checkArrival(
      RouteOperationType operation, double length, boolean passengers, boolean eligible) {
    UUID id = UUID.randomUUID();
    UUID worldId = UUID.randomUUID();
    NodeId throat = NodeId.of("SURC:D:HHU:1:001");
    NodeId track = NodeId.of("SURC:D:HHU:1");
    RouteDefinition route =
        new RouteDefinition(RouteId.of("r"), List.of(throat, track), Optional.empty());
    TagStore tags = new TagStore("train-1", "FTA_ROUTE_ID=" + id, "FTA_ROUTE_INDEX=0");
    ConfigManager config = mock(ConfigManager.class);
    when(config.current()).thenReturn(testConfigView(20, 20.0));
    RouteDefinitionCache defs = mock(RouteDefinitionCache.class);
    when(defs.findById(id)).thenReturn(Optional.of(route));
    var record = mock(RouteDefinitionCache.RouteRecord.class);
    var metadata = mock(org.fetarute.fetaruteTCAddon.company.model.Route.class);
    when(metadata.operationType()).thenReturn(operation);
    when(record.route()).thenReturn(metadata);
    when(defs.findRecord(id)).thenReturn(Optional.of(record));
    RouteStop stop =
        new RouteStop(
            id,
            1,
            Optional.empty(),
            Optional.of(track.value()),
            Optional.empty(),
            RouteStopPassType.PASS,
            Optional.of("DSTY " + track.value()));
    when(defs.findStop(route.id(), 1)).thenReturn(Optional.of(stop));
    var occupancy = mockOccupancyManager();
    var graph = mock(RailGraphService.class);
    when(graph.getSnapshot(worldId))
        .thenReturn(
            Optional.of(
                new RailGraphService.RailGraphSnapshot(
                    graphWithSingleEdge(throat, track, 36), Instant.now())));
    var registry = new RouteProgressRegistry();
    registry.recordArrival("train-1", id, route, 0, throat, tags.properties(), Instant.now());
    var service =
        new RuntimeDispatchService(
            occupancy,
            graph,
            defs,
            registry,
            mock(SignNodeRegistry.class),
            mock(LayoverRegistry.class),
            new DwellRegistry(),
            config,
            null,
            new TrainConfigResolver(),
            null);
    FakeTrain train = new FakeTrain(worldId, tags.properties(), false);
    train.playerPassengers = passengers;
    train.estimatedTrainLengthBlocks = OptionalDouble.of(length);
    var event = mock(com.bergerkiller.bukkit.tc.events.SignActionEvent.class);
    var world = mock(org.bukkit.World.class);
    when(world.getUID()).thenReturn(worldId);
    when(event.getWorld()).thenReturn(world);
    when(event.getAction()).thenReturn(SignActionType.MEMBER_ENTER);
    var depot = new SignNodeDefinition(track, NodeType.DEPOT, Optional.empty(), Optional.empty());
    service
        .returnInspections()
        .setListener(
            (name, node, identity, start) -> {
              assertEquals(track.value(), node);
              assertEquals(eligible, start.getAsBoolean());
              return eligible;
            });
    var curve = org.fetarute.fetaruteTCAddon.dispatcher.eta.model.SpeedCurve.defaults();
    var inspections = service.returnInspections();
    assertTrue(inspections.braking(train, track, 8.0, curve).isEmpty());
    inspections.setApproach((handle, node) -> OptionalDouble.of(8.0));
    var limit = inspections.braking(train, track, 8.0, curve).orElseThrow();
    assertTrue(limit.limitBps(0) > limit.limitBps(5));
    assertTrue(limit.limitBps(5) > limit.limitBps(8));
    assertEquals(0.6, limit.limitBps(10), 0.01);
    assertTrue(inspections.braking(train, track, 0.4, curve).isEmpty());
    assertTrue(inspections.braking(train, track, 8.0, null).isEmpty());
    inspections.setApproach((handle, node) -> OptionalDouble.empty());
    when(tags.properties().getDestination()).thenReturn(track.value());
    registry.updateSignal("train-1", SignalAspect.PROCEED, Instant.now());
    assertEquals(
        eligible,
        service
            .returnInspections()
            .canApproach(train, registry.get("train-1").orElseThrow(), track));
    assertEquals(0, train.stopCalls);
    assertEquals(0, registry.get("train-1").orElseThrow().currentIndex());
    var stale = registry.get("train-1").orElseThrow();
    registry.updateSignal("train-1", SignalAspect.STOP, Instant.now());
    assertFalse(service.returnInspections().canApproach(train, stale, track));
    assertFalse(service.returnInspections().tryArrive(train, stale, track));
    assertFalse(
        service.returnInspections().tryArrive(train, registry.get("train-1").orElseThrow(), track));
    assertEquals(0, train.stopCalls);
    assertEquals(0, registry.get("train-1").orElseThrow().currentIndex());
    registry.updateSignal("train-1", SignalAspect.PROCEED, Instant.now());
    assertEquals(
        eligible,
        service.returnInspections().tryArrive(train, registry.get("train-1").orElseThrow(), track));
    if (!eligible) {
      assertEquals(0, train.stopCalls);
      assertEquals(0, registry.get("train-1").orElseThrow().currentIndex());
      service.handleProgressTrigger(train, event, depot);
      assertEquals(1, train.destroyCalls);
      assertEquals(0, train.launchCalls);
      return;
    }
    assertEquals(1, registry.get("train-1").orElseThrow().currentIndex());
    assertTrue(train.stopCalls > 0);
    assertEquals(SignalAspect.STOP, registry.get("train-1").orElseThrow().lastSignal());
    assertEquals(0, train.destroyCalls);
    service
        .returnInspections()
        .setListener(
            (name, node, identity, start) -> {
              assertFalse(start.getAsBoolean());
              return true;
            });
    service.handleSignalTick(train, false);
    assertEquals(SignalAspect.STOP, registry.get("train-1").orElseThrow().lastSignal());
    assertEquals(0, train.destroyCalls);
    service.returnInspections().setListener((name, node, identity, start) -> false);
    service.handleSignalTick(train, false);
    assertEquals(1, train.destroyCalls);
    assertEquals(0, train.launchCalls);
    verify(occupancy, never()).releaseByTrain("train-1");
    service.handleTrainRemoved("train-1");
    verify(occupancy).releaseByTrain("train-1");
  }
}
