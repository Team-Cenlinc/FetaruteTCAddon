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
import org.fetarute.fetaruteTCAddon.drive.DriveConfig;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverGuidance;
import org.junit.jupiter.api.Test;

/** 人工驾驶预告的测距和只读边界。 */
class DriverPreviewSamplerTest {
  @Test
  void distantCautionAdvancesWithHeadAndStillCoversOverspeedBraking() {
    var settings = testConfigView(20, 16, 3, 2).runtimeSettings();
    var risk = OptionalLong.of(5000);
    var lookahead =
        new SignalLookahead.LookaheadResult(
            risk,
            risk,
            OptionalLong.empty(),
            SignalAspect.PROCEED,
            List.of(new SignalLookahead.EdgeSpeedConstraint(0, 16)),
            true);
    var entry =
        RuntimeDispatchService.DriverPreviewSampler.distantCautionEntry(
                lookahead, settings, 0, 12, 1.2)
            .orElseThrow();
    assertTrue(entry > 0 && entry <= 5000 - 192);
    assertEquals(
        1,
        RuntimeDispatchService.DriverPreviewSampler.distantCautionEntry(
                lookahead, settings, entry - 1, 12, 1.2)
            .orElseThrow());
    assertTrue(
        RuntimeDispatchService.DriverPreviewSampler.distantCautionEntry(
                lookahead, settings, entry, 12, 1.2)
            .isEmpty());
    assertTrue(
        RuntimeDispatchService.DriverPreviewSampler.distantCautionEntry(
                lookahead, settings, 4500, 40, 1.2)
            .isEmpty());
    assertTrue(
        RuntimeDispatchService.DriverPreviewSampler.distantCautionEntry(
                lookahead, settings, 0, 12, Double.NaN)
            .isEmpty());
  }

  /**
   * SURC 实际短边为 77、53、57、49、31 格。另接一段模拟来向，覆盖刚过 002 才轮到巡检的相位。 假定前车一直占用末节点，本站通过。每次完整取样间只推里程，同时记录五种 HUD
   * 刷新相位。
   */
  @Test
  void surcShortEdgesGiveFiveSecondsBeforeBrakeAcrossAllRefreshPhases() {
    var nodes =
        List.of(
                "JBS:CSB:2:001",
                "JBS:CSB:2:002",
                "JBS:CSB:2:003",
                "JBS:CSB:2:004",
                "S:CSB:2",
                "CSB:HAS:2:001",
                "CSB:HAS:2:002")
            .stream()
            .map(id -> NodeId.of("SURC:" + id))
            .toList();
    RailGraph graph = graphWithConflictFreeLinearPath(nodes, List.of(77, 77, 53, 57, 49, 31));
    var route = new RouteDefinition(RouteId.of("SURC"), nodes, Optional.empty());
    var manager =
        new SimpleOccupancyManager((id, res) -> Duration.ZERO, SignalAspectPolicy.defaultPolicy());
    assertTrue(
        manager
            .acquire(
                new OccupancyRequest(
                    "leader",
                    Optional.empty(),
                    Instant.EPOCH,
                    List.of(OccupancyResource.forNode(nodes.getLast())),
                    Map.of()))
            .allowed());
    var claims = manager.snapshotClaims();
    var service =
        new RuntimeDispatchServiceTest()
            .createMinimalService(manager, new ArrayList<>(), SmartDispatcherMode.ENFORCE);
    var builder = new OccupancyRequestBuilder(graph, 3, 2, 0, 0);
    double limit = 60 / 3.6;
    var settings = testConfigView(20, limit, 3, 2).runtimeSettings();
    var green =
        new DriverDirective(
            SignalAspect.PROCEED, null, limit, limit, true, OptionalLong.empty(), null);
    var decision = new OccupancyDecision(true, Instant.EPOCH, SignalAspect.PROCEED, List.of());
    var config = DriveConfig.defaults();
    int interval = config.hudIntervalTicks();
    for (int kmh : List.of(49, 50)) {
      var samples = new java.util.IntSummaryStatistics();
      double speed = kmh / 3.6;
      var input =
          new DriverGuidance.Input(
              speed,
              false,
              limit,
              limit,
              Double.NaN,
              Double.NaN,
              List.of(),
              0,
              1.2,
              1.0 / 3,
              1,
              false);
      for (int phase = 0; phase < 20; phase++) {
        int[] now = {0};
        var preview = new DriverSignalPreview(() -> now[0] * speed / 20, () -> now[0]);
        preview.update(
            speed,
            1.2,
            1.0 / 3,
            config.driver().cautionLeadSeconds(),
            config.driver().directiveStaleTicks());
        int[] prepare = new int[interval];
        int[] brake = new int[interval];
        java.util.Arrays.fill(prepare, Integer.MIN_VALUE);
        java.util.Arrays.fill(brake, Integer.MIN_VALUE);
        for (int tick = phase - 20; tick * speed / 20 < 129; tick++) {
          now[0] = tick;
          double position = tick * speed / 20;
          if (Math.floorMod(tick, 20) == phase) {
            int index = position < 0 ? 0 : position < 77 ? 1 : 2;
            long progress = Math.round(position - (index - 1) * 77);
            var context =
                builder
                    .buildContextFromNodes(
                        "driver", Optional.of(route.id()), nodes, index, Instant.EPOCH, 0)
                    .orElseThrow();
            RuntimeDispatchService.DriverPreviewSampler.sample(
                service,
                preview,
                graph,
                settings,
                route,
                nodes,
                nodes,
                index,
                progress,
                OptionalLong.empty(),
                OptionalLong.of(267 - (index - 1) * 77 - progress),
                context,
                context.request(),
                decision);
            preview.caution(10);
          }
          var next = preview.next(green).orElseThrow();
          assertFalse(next.riskOnly(), "应按 004 变灯点引导，不应按占用位置引导");
          assertTrue(preview.possibleStopBlocks(green).orElseThrow() > next.distanceBlocks());
          assertEquals(130 - position, next.distanceBlocks(), 0.501);
          int hud = Math.floorMod(tick, interval);
          if (brake[hud] != Integer.MIN_VALUE) {
            continue;
          }
          var advice =
              DriverGuidance.evaluate(
                  input,
                  config.driver().guidance(),
                  Optional.of(next),
                  config.guidanceLeadSeconds());
          if (advice.prepare() && prepare[hud] == Integer.MIN_VALUE) {
            prepare[hud] = tick;
          }
          if (advice.brake()) {
            brake[hud] = tick;
          }
        }
        for (int hud = 0; hud < interval; hud++) {
          String scenario =
              kmh
                  + "km/h, signal="
                  + phase
                  + ", HUD="
                  + hud
                  + ", prepare="
                  + prepare[hud]
                  + ", brake="
                  + brake[hud];
          assertTrue(
              prepare[hud] != Integer.MIN_VALUE && brake[hud] != Integer.MIN_VALUE, scenario);
          samples.accept(brake[hud] - prepare[hud]);
        }
      }
      assertEquals(100, samples.getCount());
      assertTrue(samples.getMin() >= 100, () -> kmh + " km/h " + samples);
    }
    assertEquals(claims, manager.snapshotClaims());
  }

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
    var settings = testConfigView(20, 22, 3, 2).runtimeSettings();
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

    // 另一项更近的授权约束没有对应资源，不可套用远处前车的预计变灯点。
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
        OptionalLong.empty(),
        OptionalLong.of(60),
        context,
        context.request(),
        decision);
    preview.caution(10);
    var nearer = preview.next(green).orElseThrow();
    assertTrue(nearer.riskOnly());
    assertEquals(60, nearer.distanceBlocks());
    verify(scan, times(2)).scanAdvisoryRisks(any());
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
        testConfigView(20, 22, 3, 2).runtimeSettings(),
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
    preview.caution(10);
    assertEquals(
        120, preview.next(green).orElseThrow().distanceBlocks(), "第五条边在推进两次后进入三边窗口，不能当作第四条边的末节点");
    assertEquals(claims, manager.snapshotClaims());
  }

  /** ZKW → HHU：前车风险仍有 89 格，列车被拒时却只能开到前方 7 格的路由节点。 */
  @Test
  void riskStopsAtFirstRouteNodeOrShorterTokenOnlyWithRealEvidence() {
    var nodes = List.of(NodeId.of("A"), NodeId.of("B"), NodeId.of("C"), NodeId.of("D"));
    var graph = graphWithConflictFreeLinearPath(nodes, List.of(110, 49, 33));
    var context =
        new OccupancyRequestBuilder(graph, 3, 0, 0, 0)
            .buildContextFromNodes("driver", Optional.empty(), nodes, 0, Instant.EPOCH, 0)
            .orElseThrow();
    var token =
        new MovementAuthorizationToken(
            "driver",
            1,
            Instant.EPOCH,
            nodes.getFirst(),
            nodes.get(1),
            Optional.of(nodes.get(2)),
            2,
            context.request().resourceList(),
            SignalAspect.CAUTION);
    var risk = OptionalLong.of(89);
    var remaining =
        RuntimeDispatchService.DriverPreviewSampler.stopRiskDistance(risk, token, context, 103);
    assertEquals(7, remaining.orElseThrow());
    var preview = new DriverSignalPreview(() -> 0, () -> 1);
    preview.update(9.4, 1.2, 0.3, 5, 40);
    preview.observeStopRisk(remaining, 2);
    var yellow =
        new DriverDirective(SignalAspect.CAUTION, null, 10, 10, true, OptionalLong.empty(), null);
    assertEquals(5, preview.next(yellow).orElseThrow().distanceBlocks());
    assertEquals(
        OptionalLong.empty(),
        RuntimeDispatchService.DriverPreviewSampler.stopRiskDistance(
            OptionalLong.empty(), token, context, 103));
    assertEquals(
        OptionalLong.of(3),
        RuntimeDispatchService.DriverPreviewSampler.stopRiskDistance(
            OptionalLong.of(3), token, context, 103));
    var shorter =
        new MovementAuthorizationToken(
            "driver",
            2,
            Instant.EPOCH,
            nodes.getFirst(),
            nodes.get(2),
            Optional.of(nodes.get(1)),
            1,
            context.request().resourceList(),
            SignalAspect.CAUTION);
    assertEquals(
        remaining,
        RuntimeDispatchService.DriverPreviewSampler.stopRiskDistance(risk, shorter, context, 103));
    assertEquals(
        risk,
        RuntimeDispatchService.DriverPreviewSampler.stopRiskDistance(risk, null, context, 103));
  }
}
