package org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.coasters.CoasterRailType;
import com.bergerkiller.bukkit.coasters.tracks.TrackConnection;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.controller.components.RailState;
import com.bergerkiller.bukkit.tc.controller.spawnable.SpawnableGroup;
import com.bergerkiller.bukkit.tc.controller.spawnable.SpawnableGroup.SpawnMode;
import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import com.bergerkiller.bukkit.tc.utils.TrackWalkingPoint;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainSpawnTagInitializer;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainTagHelper;
import org.fetarute.fetaruteTCAddon.integration.tcc.TccNodePositions;
import org.junit.jupiter.api.Test;

class TrainCartsDepotSpawnerTest {

  @Test
  void depotAnchorKeepsTailOnRailsWithoutMovingThroughTracks() {
    TrackWalkingPoint behind = mock(TrackWalkingPoint.class);
    when(behind.move(5.0)).thenReturn(true);
    assertEquals(
        SpawnMode.DEFAULT, TrainCartsDepotSpawner.depotSpawnMode(behind, 10).orElseThrow());
    verify(behind).skipFirst();

    TrackWalkingPoint terminal = mock(TrackWalkingPoint.class);
    terminal.failReason = TrackWalkingPoint.FailReason.NO_RAIL;
    assertEquals(
        SpawnMode.DEFAULT_EDGE, TrainCartsDepotSpawner.depotSpawnMode(terminal, 9.6).orElseThrow());
    verify(terminal).move(4.8);
    terminal.failReason = TrackWalkingPoint.FailReason.LOOP_DETECTED;
    assertTrue(TrainCartsDepotSpawner.depotSpawnMode(terminal, 10).isEmpty());
    terminal.failReason = TrackWalkingPoint.FailReason.CYCLIC_PATH;
    assertTrue(TrainCartsDepotSpawner.depotSpawnMode(terminal, 10).isEmpty());
  }

  /** 真实 TCC 轨端向外试走会原地报 CYCLIC_PATH。端点必须按车尾边缘寻位，放不下时不能退回中心。 */
  @Test
  void tccDepotEdgeUsesVerifiedEndpointOnly() {
    RailPiece piece = mock(RailPiece.class);
    Block block = mock(Block.class);
    CoasterRailType type = mock(CoasterRailType.class);
    TrackNode node = mock(TrackNode.class);
    TrackConnection connection = mock(TrackConnection.class);
    when(piece.type()).thenReturn(type);
    when(piece.block()).thenReturn(block);
    when(type.getNodes(block)).thenReturn(List.of(node));
    Vector anchor = new Vector(144.5, 88.0625, 117.5);
    when(node.getPosition()).thenReturn(anchor);
    when(node.getConnections()).thenReturn(List.of(connection));
    RailState state = mock(RailState.class);
    when(state.railPiece()).thenReturn(piece);
    when(state.positionLocation())
        .thenReturn(new Location(null, anchor.getX(), anchor.getY(), anchor.getZ()));
    SpawnableGroup group = mock(SpawnableGroup.class);
    assertTrue(TrainCartsDepotSpawner.depotLocations(group, state, Double.NaN).isEmpty());
    assertTrue(TrainCartsDepotSpawner.depotLocations(group, state, 9.95).isEmpty());
    verify(group).findSpawnLocations(state, SpawnMode.DEFAULT_EDGE);
    verify(group, never()).findSpawnLocations(state, SpawnMode.DEFAULT);
    verify(state, never()).cloneAndInvertMotion();
    assertFalse(TccNodePositions.isEndpoint(piece, anchor.clone().add(new Vector(0, 0, 1))));
    when(type.getNodes(block)).thenReturn(List.of(node, node));
    assertFalse(TccNodePositions.isEndpoint(piece, anchor));
    when(type.getNodes(block)).thenReturn(List.of(node));
    when(node.getConnections()).thenReturn(List.of(connection, connection));
    assertFalse(TccNodePositions.isEndpoint(piece, anchor));
  }

  /** 已选出库节点也必须符合原始 DYNAMIC；不能借票据字段绕过空集合或受限选择器。 */
  @Test
  void selectedDepotCannotBypassDynamicMembership() {
    var registry = mock(org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry.class);
    var spawner =
        new TrainCartsDepotSpawner(
            mock(org.fetarute.fetaruteTCAddon.FetaruteTCAddon.class), registry, message -> {});
    var provider = mock(org.fetarute.fetaruteTCAddon.storage.api.StorageProvider.class);
    var routes = mock(org.fetarute.fetaruteTCAddon.company.repository.RouteRepository.class);
    when(provider.routes()).thenReturn(routes);
    java.util.UUID routeId = java.util.UUID.randomUUID();
    when(routes.findById(routeId))
        .thenReturn(
            java.util.Optional.of(mock(org.fetarute.fetaruteTCAddon.company.model.Route.class)));
    for (String selector : List.of("[3]", "[1,3,5]", "[]")) {
      var service =
          new SpawnService(
              new SpawnServiceKey(routeId),
              java.util.UUID.randomUUID(),
              "C",
              java.util.UUID.randomUUID(),
              "OP",
              java.util.UUID.randomUUID(),
              "L",
              routeId,
              "R",
              java.time.Duration.ofSeconds(30),
              "DYNAMIC:OP:D:DEP:" + selector);
      var ticket =
          new SpawnTicket(
              java.util.UUID.randomUUID(),
              service,
              java.time.Instant.EPOCH,
              java.time.Instant.EPOCH,
              0,
              1,
              java.util.Optional.of("OP:D:DEP:2"),
              java.util.Optional.empty());
      assertTrue(spawner.spawn(provider, ticket, "train", java.time.Instant.EPOCH).isEmpty());
    }
    org.mockito.Mockito.verifyNoInteractions(registry);
  }

  /** 已选股道在允许集合内、或派票时还没选出具体股道（仍是 DYNAMIC）时，出车器与派票器一样放行，接着去找车库牌子。 */
  @Test
  void aLegalSelectedDepotPassesValidationAndLooksUpTheSign() {
    for (String selected : List.of("OP:D:DEP:2", "DYNAMIC:OP:D:DEP:[1:3]", " ")) {
      var registry = mock(org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry.class);
      when(registry.snapshotInfos()).thenReturn(Map.of());
      var spawner =
          new TrainCartsDepotSpawner(
              mock(org.fetarute.fetaruteTCAddon.FetaruteTCAddon.class), registry, message -> {});
      var provider = mock(org.fetarute.fetaruteTCAddon.storage.api.StorageProvider.class);
      var routes = mock(org.fetarute.fetaruteTCAddon.company.repository.RouteRepository.class);
      when(provider.routes()).thenReturn(routes);
      java.util.UUID routeId = java.util.UUID.randomUUID();
      when(routes.findById(routeId))
          .thenReturn(
              java.util.Optional.of(mock(org.fetarute.fetaruteTCAddon.company.model.Route.class)));
      var service =
          new SpawnService(
              new SpawnServiceKey(routeId),
              java.util.UUID.randomUUID(),
              "C",
              java.util.UUID.randomUUID(),
              "OP",
              java.util.UUID.randomUUID(),
              "L",
              routeId,
              "R",
              java.time.Duration.ofSeconds(30),
              "DYNAMIC:OP:D:DEP:[1:3]");
      var ticket =
          new SpawnTicket(
              java.util.UUID.randomUUID(),
              service,
              java.time.Instant.EPOCH,
              java.time.Instant.EPOCH,
              0,
              1,
              java.util.Optional.of(selected),
              java.util.Optional.empty());

      assertTrue(spawner.spawn(provider, ticket, "train", java.time.Instant.EPOCH).isEmpty());
      verify(registry, org.mockito.Mockito.atLeastOnce()).snapshotInfos();
    }
  }

  @Test
  void spawnOwnerIdentityOverridesInheritedTemplateTagBeforeSignalRefresh() {
    MutableTrainProperties train =
        new MutableTrainProperties(
            "train1", "  FTA_TRAIN_NAME = train1  ", "FTA_ROUTE_CODE=template-route");

    TrainCartsDepotSpawner.initializeSpawnOwner(train.properties(), "SURC-WS-LC-9420");

    assertEquals("SURC-WS-LC-9420", train.properties().getTrainName());
    assertEquals(
        "SURC-WS-LC-9420",
        TrainTagHelper.readTagValue(train.properties(), RouteProgressRegistry.TAG_TRAIN_NAME)
            .orElseThrow());
    assertEquals(1L, train.countTag(RouteProgressRegistry.TAG_TRAIN_NAME));
  }

  @Test
  void spawnOwnerTagSurvivesTrainRenameFailureForStartupRecovery() {
    MutableTrainProperties train = new MutableTrainProperties("train1");
    doThrow(new IllegalStateException("rename-failed"))
        .when(train.properties())
        .setTrainName(anyString());

    assertThrows(
        IllegalStateException.class,
        () -> TrainCartsDepotSpawner.initializeSpawnOwner(train.properties(), "SURC-DS-LW-1001"));

    assertEquals(
        "SURC-DS-LW-1001",
        TrainTagHelper.readTagValue(train.properties(), RouteProgressRegistry.TAG_TRAIN_NAME)
            .orElseThrow());
  }

  @Test
  void spawnLifecycleTagsReplaceInheritedTemplateStateAndClearControlState() {
    MutableTrainProperties train =
        new MutableTrainProperties(
            "train1",
            "FTA_DEPOT_ID=SURC:D:LWN:2",
            "FTA_DEPOT_ID=SURC:D:OLD:1",
            "FTA_ROUTE_ID=old-route",
            "FTA_RUN_ID=old-run",
            "FTA_DEST_CODE=OLD",
            "FTA_DEST_NAME=Old_Terminal",
            "FTA_ROUTE_INDEX=9",
            "FTA_ROUTE_UPDATED_AT=9999999999999",
            "FTA_OP_TRIPS=99",
            "FTA_OP_MAX=100",
            "FTA_SPAWN_GROUP=old-group",
            "FTA_TICKET_ID=old-ticket",
            TrainSpawnTagInitializer.TAG_MATERIALIZED_ROLLBACK_PENDING + "=true",
            "FTA_LAST_LAUNCH_AT=9999999999999",
            "FTA_LAST_SPEED_CMD_BPS=20.0",
            "FTA_LAST_SPEED_CMD_AT=9999999999999",
            "FTA_DOOR_FIRST_STOP_DONE=true",
            "FTA_MANUAL_HOLD=true",
            "FTA_PRIORITY=42",
            "FTA_BYPASS");
    Map<String, String> current =
        Map.of(
            "FTA_RUN_ID",
            "new-run",
            "FTA_ROUTE_ID",
            "new-route",
            "FTA_ROUTE_CODE",
            "MT-1N_Short",
            "FTA_LINE_CODE",
            "MT-1N",
            "FTA_OPERATOR_CODE",
            "SURC",
            "FTA_PATTERN",
            "CREATE",
            "FTA_DEPOT_ID",
            "SURC:D:OFL:1",
            TrainSpawnTagInitializer.TAG_SPAWN_ORIGIN_PENDING,
            "true",
            "FTA_SPAWN_PATTERN",
            "metro-pattern",
            "FTA_RUN_AT",
            "123456789");

    TrainSpawnTagInitializer.replaceLifecycleTags(train.properties(), current);

    assertEquals(
        "SURC:D:OFL:1",
        TrainTagHelper.readTagValue(train.properties(), "FTA_DEPOT_ID").orElseThrow());
    assertEquals(
        "new-route", TrainTagHelper.readTagValue(train.properties(), "FTA_ROUTE_ID").orElseThrow());
    for (String key : current.keySet()) {
      assertEquals(1L, train.countTag(key), () -> key + " 必须只有一个规范值");
    }
    assertFalse(TrainTagHelper.readTagValue(train.properties(), "FTA_DEST_CODE").isPresent());
    assertFalse(TrainTagHelper.readTagValue(train.properties(), "FTA_DEST_NAME").isPresent());
    assertFalse(TrainTagHelper.readTagValue(train.properties(), "FTA_ROUTE_INDEX").isPresent());
    assertFalse(TrainTagHelper.readTagValue(train.properties(), "FTA_OP_TRIPS").isPresent());
    assertFalse(TrainTagHelper.readTagValue(train.properties(), "FTA_TICKET_ID").isPresent());
    assertFalse(
        TrainTagHelper.readTagValue(
                train.properties(), TrainSpawnTagInitializer.TAG_MATERIALIZED_ROLLBACK_PENDING)
            .isPresent());
    assertFalse(TrainTagHelper.readTagValue(train.properties(), "FTA_LAST_LAUNCH_AT").isPresent());
    assertFalse(
        TrainTagHelper.readTagValue(train.properties(), "FTA_LAST_SPEED_CMD_BPS").isPresent());
    assertFalse(
        TrainTagHelper.readTagValue(train.properties(), "FTA_LAST_SPEED_CMD_AT").isPresent());
    assertFalse(
        TrainTagHelper.readTagValue(train.properties(), "FTA_DOOR_FIRST_STOP_DONE").isPresent());
    assertFalse(TrainTagHelper.readTagValue(train.properties(), "FTA_MANUAL_HOLD").isPresent());
    assertEquals(
        "42", TrainTagHelper.readTagValue(train.properties(), "FTA_PRIORITY").orElseThrow());
    assertEquals(1L, train.countTag("FTA_PRIORITY"), "保存模板声明的人工调度优先级必须保留");
    assertEquals(1L, train.countTag("FTA_BYPASS"), "保存模板声明的牌子旁路能力必须保留");
  }

  /**
   * 2026-09-30 实服：spawn pattern 的存档没开 keepChunksLoaded，出库车第一个物理 tick 就因 5x5 区块区未全部加载被 TrainCarts
   * 卸载，冻结在出库口， 下一班叠在同一锚点。FTA 的占用模型假设受管列车一直被模拟，出库车必须常驻加载，不能依赖存档配置。
   */
  @Test
  void spawnedTrainIsForcedToKeepItsChunksLoadedWhenThePatternDoesNotSayso() {
    TrainProperties properties = mock(TrainProperties.class);
    when(properties.isKeepingChunksLoaded()).thenReturn(false);

    boolean changed = TrainCartsDepotSpawner.ensureKeepChunksLoaded(properties);

    assertTrue(changed);
    verify(properties).setKeepChunksLoaded(true);
  }

  @Test
  void spawnedTrainThatAlreadyKeepsChunksLoadedIsLeftAlone() {
    TrainProperties properties = mock(TrainProperties.class);
    when(properties.isKeepingChunksLoaded()).thenReturn(true);

    boolean changed = TrainCartsDepotSpawner.ensureKeepChunksLoaded(properties);

    assertFalse(changed);
    verify(properties, never()).setKeepChunksLoaded(anyBoolean());
  }

  /**
   * 物理编组一旦生成就必须先把身份返回上层，可失败的初始化不能在返回前冒泡（smart-dispatcher.md 出库事务）： 否则出库被当作抛异常重试，而无 tag
   * 的编组已经在出库锚点上，成为无主幽灵车。
   */
  @Test
  void keepChunksLoadedFailuresNeverEscapeTheSpawnTransaction() {
    TrainProperties properties = mock(TrainProperties.class);
    when(properties.isKeepingChunksLoaded()).thenReturn(false);
    doThrow(new IllegalStateException("chunk-holder-failed"))
        .when(properties)
        .setKeepChunksLoaded(true);

    assertFalse(TrainCartsDepotSpawner.ensureKeepChunksLoaded(properties));

    TrainProperties unreadable = mock(TrainProperties.class);
    when(unreadable.isKeepingChunksLoaded()).thenThrow(new IllegalStateException("unloaded"));
    assertFalse(TrainCartsDepotSpawner.ensureKeepChunksLoaded(unreadable));
  }

  /** 提供可变 TrainProperties 名称与 tag，复现 spawn pattern 继承模板身份的真实行为。 */
  private static final class MutableTrainProperties {
    private final TrainProperties properties = mock(TrainProperties.class);
    private final AtomicReference<String> trainName;
    private final List<String> tags;

    private MutableTrainProperties(String initialTrainName, String... initialTags) {
      trainName = new AtomicReference<>(initialTrainName);
      tags = new ArrayList<>(Arrays.asList(initialTags));
      when(properties.getTrainName()).thenAnswer(ignored -> trainName.get());
      when(properties.hasTags()).thenAnswer(ignored -> !tags.isEmpty());
      when(properties.getTags()).thenAnswer(ignored -> List.copyOf(tags));
      doAnswer(
              invocation -> {
                trainName.set(invocation.getArgument(0));
                return null;
              })
          .when(properties)
          .setTrainName(anyString());
      doAnswer(
              invocation -> {
                for (Object argument : invocation.getArguments()) {
                  if (argument instanceof String tag) {
                    tags.add(tag);
                  }
                }
                return null;
              })
          .when(properties)
          .addTags(any(String[].class));
      doAnswer(
              invocation -> {
                for (Object argument : invocation.getArguments()) {
                  if (argument instanceof String tag) {
                    tags.remove(tag);
                  }
                }
                return null;
              })
          .when(properties)
          .removeTags(any(String[].class));
    }

    private TrainProperties properties() {
      return properties;
    }

    private long countTag(String key) {
      String prefix = key + "=";
      return tags.stream()
          .map(tag -> tag == null ? "" : tag.trim())
          .filter(tag -> tag.equals(key) || tag.startsWith(prefix))
          .count();
    }
  }
}
