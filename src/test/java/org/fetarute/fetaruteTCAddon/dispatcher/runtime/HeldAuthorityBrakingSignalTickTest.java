package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.sectionlessGraph;
import static org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.testConfigView;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.controller.components.RailState;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.FakeTrain;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.TagStore;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainConfigResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.ControlDiagnostics;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.AuthorizationPurpose;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ClaimRole;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequest;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ResourceIntent;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspectPolicy;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.junit.jupiter.api.Test;

/**
 * 运行中延伸授权被拒：沿已持有的授权刹到终点前，而不是当拍清零速度、把前方授权放掉。
 *
 * <p>夹具 A —100— B —50— C —50— D —100— E（route A→E），列车 10 bps、减速度 1。车头 x=70 时一拍放行，窗口到 C；随后 DS 占住 D。
 * 车头走到 x=95，窗口要伸到 D、被拒——以前当拍停车并只留 A、A→B；现在前方 B→C、C 仍归本车，限速沿“到 C 前 2 格”的制动曲线收敛。
 * 夹具带完整的联锁足迹目录，停车保持才会按实际车体收缩；目录不完整时一律 fail-retain，分不出新旧行为。
 */
class HeldAuthorityBrakingSignalTickTest {

  private static final String TRAIN = "SURC-MT-LO-6900";
  private static final String BLOCKER = "SURC-DS-LH-0368";
  private static final NodeId A = NodeId.of("SURC:OFL:MLU:2:001");
  private static final NodeId B = NodeId.of("SURC:OFL:MLU:2:002");
  private static final NodeId C = NodeId.of("SURC:OFL:MLU:2:003");
  private static final NodeId D = NodeId.of("SURC:OFL:MLU:2:004");
  private static final NodeId E = NodeId.of("SURC:S:OFL:2");
  private static final OccupancyResource EDGE_BC =
      OccupancyResource.forEdge(EdgeId.undirected(B, C));
  private static final OccupancyResource NODE_C = OccupancyResource.forNode(C);
  private static final OccupancyResource EDGE_CD =
      OccupancyResource.forEdge(EdgeId.undirected(C, D));

  /** 现场回放只读实际硬授权。保留用于刹车的旧令牌不能被解释为新放行。 */
  @Test
  void readOnlyReplayRequiresCurrentClaimsAndNeverRefreshesThem() {
    var scenario = new Scenario();
    scenario.grantWindowToC(ResourceIntent.MOVEMENT_REQUIRED);
    var claims = scenario.manager.snapshotClaims();
    var version = scenario.manager.version();
    var token = scenario.service.movementAuthorityView(TRAIN).orElseThrow();
    assertTrue(
        scenario.service.peekActiveMovementAuthority(TRAIN, Instant.now()).orElseThrow() == token);
    assertTrue(scenario.service.peekActiveMovementAuthority(TRAIN + "~a", Instant.now()).isEmpty());
    assertTrue(
        scenario
            .service
            .peekActiveMovementAuthority(TRAIN, token.issuedAt().minusNanos(1))
            .isEmpty());
    assertEquals(claims, scenario.manager.snapshotClaims());
    assertEquals(version, scenario.manager.version());
    scenario.manager.releaseResource(EDGE_BC, Optional.of(TRAIN));
    assertTrue(scenario.service.peekActiveMovementAuthority(TRAIN, Instant.now()).isEmpty());
    assertTrue(scenario.manager.getClaim(EDGE_BC).isEmpty());

    // 拆编后别名取得同一条边，账本仍以逻辑车名协调，但回放不能拼接两列车的证据。
    String split = TRAIN + "~a";
    assertTrue(
        scenario
            .manager
            .acquire(
                new OccupancyRequest(
                    split, Optional.empty(), Instant.now(), List.of(EDGE_BC), Map.of()))
            .allowed());
    assertEquals(split, scenario.manager.getClaim(EDGE_BC).orElseThrow().trainName());
    assertTrue(scenario.service.peekActiveMovementAuthority(TRAIN, Instant.now()).isEmpty());
  }

  /** 被拒后继续刹车、下一拍仍能证明授权在手；停稳以后照旧收缩到当前位置，停因明细去掉刹车后缀。 */
  @Test
  void refusedMovingTrainBrakesWithinItsHeldAuthorityUntilItStops() {
    Scenario scenario = new Scenario();
    scenario.grantWindowToC(ResourceIntent.MOVEMENT_REQUIRED);

    FakeTrain braking = scenario.tick(95.0, true);

    assertEquals(SignalAspect.STOP, scenario.signal());
    assertEquals(0, braking.stopCalls, "有授权可刹，不当拍清零速度");
    assertEquals(0, braking.hardStopCalls);
    assertHeldByTrain(scenario.manager, EDGE_BC);
    assertHeldByTrain(scenario.manager, NODE_C);
    ControlDiagnostics firstTick = scenario.diagnostics();
    assertEquals("stop_curve", firstTick.finalLimiterSource());
    assertEquals(10.0, firstTick.finalTargetBps(), 1.0e-6, "离停车点还远：保持当前速度，不借 STOP 加速");
    assertTrue(scenario.stopDetail().endsWith(":braking=held-authority"), scenario.stopDetail());

    FakeTrain stillBraking = scenario.tick(99.0, true);

    assertEquals(0, stillBraking.stopCalls, "上一拍保住的授权下一拍仍然证明得了");
    assertHeldByTrain(scenario.manager, EDGE_BC);
    assertEquals(Math.sqrt(2.0 * (150 - 99 - 2)), scenario.diagnostics().finalTargetBps(), 1.0e-6);

    scenario.tick(99.0, false);

    assertTrue(scenario.manager.getClaim(EDGE_BC).isEmpty(), "停稳以后照旧收缩到当前位置");
    assertFalse(scenario.stopDetail().contains(":braking="), scenario.stopDetail());
  }

  /** 车头位置读不准（插值被钳到首条边末端）：退回旧行为，当拍停车、只留当前位置。 */
  @Test
  void withoutAReliableHeadPositionTheRefusedTrainStopsAtOnce() {
    Scenario scenario = new Scenario();
    scenario.grantWindowToC(ResourceIntent.MOVEMENT_REQUIRED);

    FakeTrain instant = scenario.tick(120.0, true);

    assertEquals(1, instant.stopCalls);
    assertTrue(scenario.manager.getClaim(EDGE_BC).isEmpty());
    assertTrue(scenario.manager.getClaim(NODE_C).isEmpty());
    assertTrue(
        scenario.stopDetail().endsWith(":braking=instant:head-position-unknown"),
        scenario.stopDetail());
  }

  /** 挡在前面的只是保护性占用（PROTECTIVE_RETAIN_HOLD）：同样沿已持有授权刹车。 */
  @Test
  void protectiveBlockerAheadAlsoBrakesWithinTheHeldAuthority() {
    Scenario scenario = new Scenario();
    scenario.grantWindowToC(ResourceIntent.PROTECTIVE_RETAIN);

    FakeTrain braking = scenario.tick(95.0, true);

    assertEquals(0, braking.stopCalls);
    assertHeldByTrain(scenario.manager, EDGE_BC);
    RuntimeStopState stop = scenario.service.getActiveStopState(TRAIN).orElseThrow();
    assertEquals("PROTECTIVE_RETAIN_HOLD", stop.reasonCode());
    assertTrue(stop.detail().endsWith(":braking=held-authority"), stop.detail());
  }

  /**
   * 刹车途中减速、窗口缩回 C 而取得成功，但停车时记下的阻挡 D 仍被占（最终校验 {@code active-occupancy-stop-blocker-still-held}）：
   * 不作废授权、不当拍停车，继续沿已持有授权刹车，停因留着 D；D 释放之前每一拍都如此，释放后才恢复行车信号。
   */
  @Test
  void aStopBlockerStillHeldKeepsTheMovingTrainBrakingUntilItIsReleased() {
    Scenario scenario = new Scenario();
    scenario.grantWindowToC(ResourceIntent.MOVEMENT_REQUIRED);
    scenario.tick(95.0, true);

    FakeTrain slower = scenario.tick(99.0, true, 0.4);

    RuntimeStopState stop = scenario.service.getActiveStopState(TRAIN).orElseThrow();
    assertEquals(0, slower.stopCalls, "停车记下的阻挡还在只说明不能放行，不说明要当拍停死");
    assertEquals(0, slower.hardStopCalls);
    assertEquals("BLOCKED_BY_OCCUPANCY", stop.reasonCode());
    assertFalse(stop.invalidatesAuthority());
    assertTrue(
        stop.detail().startsWith("final-authorization:active-occupancy-stop-blocker-still-held"),
        stop.detail());
    assertTrue(stop.detail().endsWith(":braking=held-authority"), stop.detail());
    assertEquals(
        List.of(OccupancyResource.forNode(D).toString()),
        stop.blockers().stream().map(RuntimeStopState.Blocker::resource).toList());
    assertEquals(SignalAspect.STOP, scenario.signal());
    assertHeldByTrain(scenario.manager, EDGE_BC);
    assertHeldByTrain(scenario.manager, NODE_C);
    assertTrue(scenario.service.movementAuthorityView(TRAIN).orElseThrow().active());
    assertTrue(scenario.service.peekActiveMovementAuthority(TRAIN, Instant.now()).isEmpty());

    FakeTrain stillBraking = scenario.tick(99.5, true, 0.3);

    assertEquals(0, stillBraking.stopCalls);
    assertEquals(SignalAspect.STOP, scenario.signal(), "阻挡未释放，下一拍照样不放行");
    assertHeldByTrain(scenario.manager, EDGE_BC);

    scenario.manager.releaseResource(OccupancyResource.forNode(D), Optional.of(BLOCKER));
    scenario.tick(99.8, true, 0.3);

    assertNotEquals(SignalAspect.STOP, scenario.signal(), "阻挡释放后恢复行车信号");
    assertTrue(scenario.service.getActiveStopState(TRAIN).isEmpty());
  }

  /** 同样的最终校验失败，但本拍开头已持有的授权不完整（C 前那条边已不在本车名下，本拍才重新拿到）：回滚照旧放掉本拍新拿的， 证明不了授权在手，退回作废授权的当拍停车。 */
  @Test
  void aStopBlockerStillHeldWithAnIncompleteHeldAuthorityStillStopsAtOnce() {
    Scenario scenario = new Scenario();
    scenario.grantWindowToC(ResourceIntent.MOVEMENT_REQUIRED);
    scenario.tick(95.0, true);
    scenario.manager.releaseResource(EDGE_BC, Optional.of(TRAIN));

    FakeTrain slower = scenario.tick(99.0, true, 0.4);

    RuntimeStopState stop = scenario.service.getActiveStopState(TRAIN).orElseThrow();
    assertEquals(1, slower.stopCalls);
    assertEquals("AUTHORIZATION_FAILURE", stop.reasonCode());
    assertTrue(stop.invalidatesAuthority());
    assertTrue(scenario.manager.getClaim(EDGE_BC).isEmpty(), "本拍新拿到的照旧随回滚放掉");
  }

  /** 沿已持有授权刹车时显示减速，控车灯仍是 STOP；剩余距离按当前车速刹不住、或停稳以后显示停车。 */
  @Test
  void brakingWithinTheHeldAuthorityIsDisplayedAsCaution() {
    Scenario scenario = new Scenario();
    scenario.grantWindowToC(ResourceIntent.MOVEMENT_REQUIRED);

    scenario.tick(95.0, true);

    assertEquals(SignalAspect.STOP, scenario.signal());
    assertEquals(SignalAspect.CAUTION, scenario.displaySignal(), "10 bps 刹 50 格，离停车点 53 格");

    scenario.tick(99.0, true);

    assertEquals(SignalAspect.STOP, scenario.displaySignal(), "离停车点 49 格，10 bps 刹不住：显示停车");

    scenario.tick(99.0, false);

    assertEquals(SignalAspect.STOP, scenario.displaySignal(), "停稳以后显示停车");
  }

  /**
   * 刹车途中前车往前挪（放掉 D、改占 C→D）：按此刻车速窗口只到 C，本拍能放行；按被挡时的车速窗口仍伸到 C→D，再提速就又被挡。 这时只给注意信号跟着慢行，C→D 也放掉以后才给绿灯。
   */
  @Test
  void aTrainRecoveringFromBrakingIsHeldAtCautionUntilItsFormerSpeedWindowIsClear() {
    Scenario scenario = new Scenario();
    scenario.grantWindowToC(ResourceIntent.MOVEMENT_REQUIRED);
    scenario.tick(95.0, true);
    assertEquals(SignalAspect.STOP, scenario.signal());
    scenario.manager.releaseResource(OccupancyResource.forNode(D), Optional.of(BLOCKER));
    scenario.occupyByBlocker(EDGE_CD, ResourceIntent.MOVEMENT_REQUIRED);

    scenario.tick(99.0, true, 0.3);

    assertEquals(SignalAspect.PROCEED_WITH_CAUTION, scenario.signal());
    assertTrue(scenario.service.getActiveStopState(TRAIN).isEmpty(), "本拍照常放行，只是不给绿灯");

    scenario.tick(99.5, true, 0.3);

    assertEquals(SignalAspect.PROCEED_WITH_CAUTION, scenario.signal(), "C→D 仍被占：保持注意");

    scenario.manager.releaseResource(EDGE_CD, Optional.of(BLOCKER));
    scenario.tick(99.8, true, 0.3);

    assertEquals(SignalAspect.PROCEED, scenario.signal(), "按被挡时车速的窗口也清了才给绿灯");
  }

  private static void assertHeldByTrain(
      SimpleOccupancyManager manager, OccupancyResource resource) {
    OccupancyClaim claim =
        manager.getClaim(resource).orElseThrow(() -> new AssertionError(resource + " 已被放掉"));
    assertEquals(TRAIN, claim.trainName());
    assertEquals(ClaimRole.MOVEMENT_REQUIRED, claim.role());
  }

  /** 一列 MT 与挡在 D 上的 DS。 */
  private static final class Scenario {
    private final UUID worldId = UUID.randomUUID();
    private final SimpleOccupancyManager manager =
        new SimpleOccupancyManager(
            (routeId, resource) -> Duration.ZERO, SignalAspectPolicy.defaultPolicy());
    private final TagStore tags =
        new TagStore(
            TRAIN,
            "FTA_OPERATOR_CODE=op",
            "FTA_LINE_CODE=l1",
            "FTA_ROUTE_CODE=r1",
            "FTA_ROUTE_INDEX=0");
    private final RouteProgressRegistry registry = new RouteProgressRegistry();
    private final RuntimeDispatchService service;

    private Scenario() {
      RouteDefinition route =
          new RouteDefinition(RouteId.of("MT-2F_Short"), List.of(A, E), Optional.empty());
      registry.initFromTags(TRAIN, tags.properties(), route);
      service = service(manager, worldId, route, registry);
    }

    /** 车头 x=70 放行一拍，窗口到 C；然后 DS 以 {@code blockerIntent} 占住 D。 */
    private void grantWindowToC(ResourceIntent blockerIntent) {
      tick(70.0, true);
      assertEquals(SignalAspect.PROCEED, signal());
      assertHeldByTrain(manager, NODE_C);
      occupyByBlocker(OccupancyResource.forNode(D), blockerIntent);
    }

    private void occupyByBlocker(OccupancyResource resource, ResourceIntent intent) {
      assertTrue(
          manager
              .acquire(
                  new OccupancyRequest(
                      BLOCKER,
                      Optional.empty(),
                      Instant.now(),
                      List.of(resource),
                      Map.of(),
                      Map.of(),
                      0,
                      AuthorizationPurpose.RUNTIME_MOVE,
                      Map.of(),
                      Map.of(resource, intent)))
              .allowed());
    }

    private FakeTrain tick(double headX, boolean moving) {
      return tick(headX, moving, moving ? 0.5 : 0.0);
    }

    private FakeTrain tick(double headX, boolean moving, double speedBlocksPerTick) {
      FakeTrain train = new FakeTrain(worldId, tags.properties(), moving, speedBlocksPerTick);
      RailState railState = mock(RailState.class);
      when(railState.positionLocation()).thenReturn(new Location(null, headX, 64.0, 0.0));
      train.railState = Optional.of(railState);
      service.handleSignalTick(train, false);
      return train;
    }

    private SignalAspect signal() {
      return registry.get(TRAIN).orElseThrow().lastSignal();
    }

    private SignalAspect displaySignal() {
      return registry.displaySignal(TRAIN).orElseThrow();
    }

    private ControlDiagnostics diagnostics() {
      return service.getDiagnostics(TRAIN).orElseThrow();
    }

    private String stopDetail() {
      return service.getActiveStopState(TRAIN).orElseThrow().detail();
    }
  }

  private static RuntimeDispatchService service(
      SimpleOccupancyManager manager,
      UUID worldId,
      RouteDefinition route,
      RouteProgressRegistry registry) {
    ConfigManager configManager = mock(ConfigManager.class);
    when(configManager.current()).thenReturn(testConfigView(20, 20.0));
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getSnapshot(worldId))
        .thenReturn(
            Optional.of(
                new RailGraphService.RailGraphSnapshot(
                    sectionlessGraph(chain(worldId)), Instant.now())));
    when(railGraphService.effectiveSpeedLimitBlocksPerSecond(
            any(), any(), any(), anyDouble(), anyDouble()))
        .thenReturn(1000.0);
    RouteDefinitionCache routeDefinitions = mock(RouteDefinitionCache.class);
    when(routeDefinitions.findByCodes("op", "l1", "r1")).thenReturn(Optional.of(route));
    return new RuntimeDispatchService(
        manager,
        railGraphService,
        routeDefinitions,
        registry,
        mock(SignNodeRegistry.class),
        mock(LayoverRegistry.class),
        new DwellRegistry(),
        configManager,
        null,
        new TrainConfigResolver(),
        message -> {});
  }

  /** A —100— B —50— C —50— D —100— E，节点沿 x 轴、坐标与边长一致。 */
  private static SimpleRailGraph chain(UUID worldId) {
    Map<NodeId, RailNode> nodes = new LinkedHashMap<>();
    nodes.put(A, railNode(A, NodeType.WAYPOINT, 0.0));
    nodes.put(B, railNode(B, NodeType.WAYPOINT, 100.0));
    nodes.put(C, railNode(C, NodeType.WAYPOINT, 150.0));
    nodes.put(D, railNode(D, NodeType.WAYPOINT, 200.0));
    nodes.put(E, railNode(E, NodeType.STATION, 300.0));
    Map<EdgeId, RailEdge> edges = new LinkedHashMap<>();
    putEdge(edges, A, B, 100);
    putEdge(edges, B, C, 50);
    putEdge(edges, C, D, 50);
    putEdge(edges, D, E, 100);
    Map<EdgeId, RailEdgeFootprint> footprints = new LinkedHashMap<>();
    int z = 0;
    for (EdgeId id : edges.keySet()) {
      footprints.put(
          id, new RailEdgeFootprint(1, true, Set.of(new RailFootprintCell(0, 64, 100 + z++))));
    }
    return new SimpleRailGraph(
        nodes, edges, Set.of(), RailInterlockingState.from(worldId, edges.keySet(), footprints));
  }

  private static RailNode railNode(NodeId id, NodeType type, double x) {
    return new SignRailNode(id, type, new Vector(x, 64.0, 0.0), Optional.empty(), Optional.empty());
  }

  private static void putEdge(Map<EdgeId, RailEdge> edges, NodeId from, NodeId to, int length) {
    EdgeId id = EdgeId.undirected(from, to);
    edges.put(id, new RailEdge(id, from, to, length, -1.0, true, Optional.empty()));
  }
}
