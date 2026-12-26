package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.graphWithConflictFreeLinearPath;
import static org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.testConfigView;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverDirective;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverSignalPreview;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SignalLookahead;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.supervisor.SmartDispatcherMode;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.AdvisoryRisk;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.AdvisoryRiskSource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyAdvisoryPreviewSupport;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyDecision;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequest;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequestBuilder;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ResourceIntent;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspectPolicy;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.junit.jupiter.api.Test;

/** 人工驾驶预告的测距和只读边界。 */
class DriverPreviewSamplerTest {
  /** 把同一份路径分别当预告和正式授权，只有后者能证明下一边可通行。 */
  @Test
  void onlyHardAuthorizedEdgeCanShowProceed() {
    var nodes = List.of(NodeId.of("A"), NodeId.of("B"), NodeId.of("C"));
    var graph = graphWithConflictFreeLinearPath(nodes, 70);
    var path =
        new OccupancyRequestBuilder(graph, 2, 0, 0, 0)
            .buildContextFromNodes("driver", Optional.empty(), nodes, 0, Instant.EPOCH, 0)
            .orElseThrow();
    var lookahead =
        new SignalLookahead.LookaheadResult(
            OptionalLong.empty(),
            OptionalLong.empty(),
            OptionalLong.empty(),
            SignalAspect.PROCEED,
            List.of(
                new SignalLookahead.EdgeSpeedConstraint(0, 22),
                new SignalLookahead.EdgeSpeedConstraint(70, 22)));
    var preview = new DriverSignalPreview(() -> 0, () -> 1);
    preview.update(18, 1, 0, 5, 40);
    preview.observe(OptionalLong.empty(), 12);
    var green =
        new DriverDirective(SignalAspect.PROCEED, null, 22, 22, true, OptionalLong.empty(), null);
    RuntimeDispatchService.DriverPreviewSampler.confirmNextEdge(
        preview, lookahead, path, path.request().asLookaheadPreview(), 10, OptionalLong.empty());
    assertTrue(preview.next(green).isEmpty());
    RuntimeDispatchService.DriverPreviewSampler.confirmNextEdge(
        preview, lookahead, path, path.request(), 10, OptionalLong.of(60));
    assertTrue(preview.next(green).isEmpty());
    RuntimeDispatchService.DriverPreviewSampler.confirmNextEdge(
        preview, lookahead, path, path.request(), 10, OptionalLong.empty());
    var next = preview.next(green).orElseThrow();
    assertEquals(SignalAspect.PROCEED, next.aspect());
    assertEquals(60, next.distanceBlocks());
    assertEquals(22, next.speedBps());
  }

  @Test
  void driverPreviewUsesEdgeLengthsAndReadOnlyClaimsBeforeNormalWindow() {
    var nodes =
        List.of(
            NodeId.of("A"),
            NodeId.of("B"),
            NodeId.of("C"),
            NodeId.of("D"),
            NodeId.of("E"),
            NodeId.of("F"));
    RailGraph graph = graphWithConflictFreeLinearPath(nodes, 120);
    var route = new RouteDefinition(RouteId.of("r"), nodes, Optional.empty());
    var manager =
        mock(
            OccupancyManager.class,
            withSettings().extraInterfaces(OccupancyAdvisoryPreviewSupport.class));
    var scan = (OccupancyAdvisoryPreviewSupport) manager;
    var resource = OccupancyResource.forNode(nodes.get(4));
    var claim =
        new OccupancyClaim(
            resource,
            "leader",
            Optional.of(route.id()),
            Instant.EPOCH,
            Duration.ZERO,
            Optional.empty());
    when(scan.scanAdvisoryRisks(any()))
        .thenAnswer(
            inv -> {
              OccupancyRequest request = inv.getArgument(0);
              assertEquals(ResourceIntent.LOOKAHEAD_PREVIEW, request.intentFor(resource));
              return List.of(
                  new AdvisoryRisk(resource, claim, AdvisoryRiskSource.OCCUPIED_NODE, "test"));
            });
    var service =
        new RuntimeDispatchServiceTest()
            .createMinimalService(manager, new ArrayList<>(), SmartDispatcherMode.ENFORCE);
    var context =
        new OccupancyRequestBuilder(graph, 3, 0, 0, 0)
            .buildContextFromNodes("driver", Optional.of(route.id()), nodes, 0, Instant.EPOCH, 0)
            .orElseThrow();
    var settings = testConfigView(20, 22).runtimeSettings();
    var green =
        new DriverDirective(SignalAspect.PROCEED, null, 22, 22, true, OptionalLong.empty(), null);
    var decision = new OccupancyDecision(true, Instant.EPOCH, SignalAspect.PROCEED, List.of());
    double[] odometer = {0};
    var preview = new DriverSignalPreview(() -> odometer[0], () -> 1);
    preview.update(18, 1, 0, 5, 40);
    RuntimeDispatchService.DriverPreviewSampler.sample(
        service,
        preview,
        graph,
        settings,
        route,
        nodes,
        nodes,
        0,
        29,
        OptionalLong.empty(),
        OptionalLong.empty(),
        context,
        context.request(),
        decision);
    assertFalse(preview.active(green));
    odometer[0] = 1;
    assertTrue(preview.active(green), "距下一边 90 格时应预告第四条边末端的风险");
    preview.caution(10);
    for (int i = 0; i < 100; i++) {
      assertEquals(90, preview.next(green).orElseThrow().distanceBlocks());
    }
    RuntimeDispatchService.DriverPreviewSampler.sample(
        service,
        preview,
        graph,
        settings,
        route,
        nodes,
        nodes,
        0,
        30,
        OptionalLong.of(310),
        OptionalLong.empty(),
        context,
        context.request(),
        decision);
    assertFalse(preview.active(green), "风险在计划停车点之后");
    verify(manager, never()).acquire(any());
    verify(scan, times(1)).scanAdvisoryRisks(any());
  }

  @Test
  void occupiedEdgeStartsBeforePlannedStopEvenWhenItsExitIsBeyondIt() {
    var nodes =
        List.of(
            NodeId.of("A"),
            NodeId.of("B"),
            NodeId.of("C"),
            NodeId.of("D"),
            NodeId.of("E"),
            NodeId.of("F"));
    RailGraph graph = graphWithConflictFreeLinearPath(nodes, 60);
    var route = new RouteDefinition(RouteId.of("r"), nodes, Optional.empty());
    var context =
        new OccupancyRequestBuilder(graph, 3, 0, 0, 0)
            .buildContextFromNodes("driver", Optional.of(route.id()), nodes, 0, Instant.EPOCH, 0)
            .orElseThrow();
    var manager =
        new SimpleOccupancyManager(
            (routeId, resource) -> Duration.ZERO, SignalAspectPolicy.defaultPolicy());
    var lastEdge = graph.edgesFrom(nodes.getLast()).iterator().next();
    var leader =
        new OccupancyRequest(
            "leader",
            Optional.empty(),
            Instant.EPOCH,
            List.of(OccupancyResource.forEdge(lastEdge.id())),
            Map.of());
    assertTrue(manager.acquire(leader).allowed());
    var claims = manager.snapshotClaims();
    var service =
        new RuntimeDispatchServiceTest()
            .createMinimalService(manager, new ArrayList<>(), SmartDispatcherMode.ENFORCE);
    var green =
        new DriverDirective(SignalAspect.PROCEED, null, 22, 22, true, OptionalLong.empty(), null);
    var preview = new DriverSignalPreview(() -> 0, () -> 1);
    preview.update(18, 1, 0, 5, 40);
    RuntimeDispatchService.DriverPreviewSampler.sample(
        service,
        preview,
        graph,
        testConfigView(20, 22).runtimeSettings(),
        route,
        nodes,
        nodes,
        0,
        0,
        OptionalLong.of(260),
        OptionalLong.empty(),
        context,
        context.request(),
        new OccupancyDecision(true, Instant.EPOCH, SignalAspect.PROCEED, List.of()));
    assertTrue(preview.active(green), "第五条边从 240 格开始占用，不能等到 300 格边末端才算");
    assertEquals(claims, manager.snapshotClaims());
  }
}
