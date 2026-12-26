package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

import com.bergerkiller.bukkit.tc.TrainCarts;
import com.bergerkiller.bukkit.tc.offline.train.OfflineGroupManager;
import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import com.bergerkiller.bukkit.tc.properties.TrainPropertiesStore;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.event.server.ServerLoadEvent;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.FakeTrain;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspectPolicy;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.junit.jupiter.api.Test;

/** 恢复只认可真实在线或离线车辆，不能把遗留属性和模板当作车辆。 */
class TrainCartsTimetableDutyStoreTest {
  private static final String DUTY =
      "FTA_TIMETABLE_DUTY=1,"
          + UUID.randomUUID()
          + ",1000,"
          + UUID.randomUUID()
          + ",2026-12-25,1,"
          + UUID.randomUUID();

  /** 同一列的所有车厢使用同一组身份，混编或局部残留不能推断为整列按表运营。 */
  private static Set<String> identity(String name) {
    UUID uid = UUID.randomUUID();
    return new LinkedHashSet<>(
        List.of(
            DUTY,
            "FTA_TRAIN_NAME=" + name,
            "FTA_TRAIN_UID=" + uid,
            "FTA_RUN_ID=" + uid,
            "FTA_ROUTE_ID=" + UUID.randomUUID()));
  }

  private static TrainProperties scheduled(String name, boolean offline) {
    var tags = identity(name);
    var train = TrainTagHelperTest.properties(List.of(tags, new LinkedHashSet<>(tags)));
    when(train.getTrainName()).thenReturn(name);
    var tc = mock(TrainCarts.class);
    var groups = mock(OfflineGroupManager.class);
    when(train.getTrainCarts()).thenReturn(tc);
    when(tc.getOfflineGroups()).thenReturn(groups);
    when(groups.contains(name)).thenReturn(offline);
    return train;
  }

  private static ServerLoadEvent loadEvent(ServerLoadEvent.LoadType type) {
    var event = mock(ServerLoadEvent.class);
    when(event.getType()).thenReturn(type);
    return event;
  }

  @Test
  void tutorialCannotRestoreOrInheritScheduledDuty() {
    TrainProperties train = scheduled("yard", true);
    train.addTags("FTA_TUTORIAL=test");
    assertFalse(TrainCartsTimetableDutyStore.isPreviousTimetableTrain(train));
    try (var store = mockStatic(TrainPropertiesStore.class)) {
      store.when(TrainPropertiesStore::getAll).thenReturn(List.of(train));
      store.when(() -> TrainPropertiesStore.exists("yard")).thenReturn(true);
      store.when(() -> TrainPropertiesStore.get("yard")).thenReturn(train);
      assertTrue(TrainSpawnTagInitializer.isTutorialTrain("yard"));
      assertFalse(TrainSpawnTagInitializer.isTutorialTrain("ordinary"));
      assertTrue(new TrainCartsTimetableDutyStore(ignored -> {}).read().isEmpty());
    }
  }

  @Test
  void previousTimetableStockUsesPhysicalRemovalBeforeReopening() {
    var world = UUID.randomUUID();
    var service =
        RuntimeDispatchServiceTest.startupReconstructionService(
            world,
            new RouteDefinition(
                RouteId.of("r"), List.of(NodeId.of("A"), NodeId.of("B")), Optional.empty()),
            new SimpleOccupancyManager(
                (routeId, resource) -> Duration.ZERO, SignalAspectPolicy.defaultPolicy()),
            ignored -> {});
    var properties = scheduled("retired", true);
    var groups = properties.getTrainCarts().getOfflineGroups();
    var done = new CompletableFuture<Boolean>();
    when(groups.destroyGroupAsync("retired")).thenReturn(done);
    var handle = new FakeTrain(world, properties, true);
    try (var store = mockStatic(TrainPropertiesStore.class)) {
      store.when(TrainPropertiesStore::getAll).thenReturn(List.of(properties));
      new TrainCartsTimetableDutyStore(ignored -> {})
          .onServerLoad(loadEvent(ServerLoadEvent.LoadType.STARTUP));
      assertTrue(service.hasMaterializedSpawnRollbackTag(properties));
      assertTrue(service.resumeMaterializedSpawnRollback(handle));
      assertEquals(1, handle.destroyCalls);
      assertEquals(1, handle.hardStopCalls);
      assertFalse(service.retryPersistentMaterializedSpawnRollbackRemovals());
      store.when(TrainPropertiesStore::getAll).thenReturn(List.of());
      assertFalse(service.retryPersistentMaterializedSpawnRollbackRemovals());
      verify(groups, times(1)).destroyGroupAsync("retired");
      done.complete(true);
      assertTrue(service.retryPersistentMaterializedSpawnRollbackRemovals());
      properties.addTags("FTA_CALL=manual");
      assertFalse(service.resumeMaterializedSpawnRollback(handle));
      assertEquals(1, handle.destroyCalls);
    }
  }

  @Test
  void startupSelectsOnlyExistingStockOnceAndReloadNeverSelects() {
    var store = new TrainCartsTimetableDutyStore(ignored -> {});
    var offline = scheduled("offline", true);
    var template = scheduled("template", false);
    var called = scheduled("called", true);
    called.addTags("FTA_CALL=manual");
    var owned = scheduled("owned", true);
    when(owned.hasOwners()).thenReturn(true);
    try (var snapshot = mockStatic(TrainPropertiesStore.class)) {
      snapshot
          .when(TrainPropertiesStore::getAll)
          .thenReturn(List.of(offline, template, called, owned));
      store.onServerLoad(loadEvent(ServerLoadEvent.LoadType.RELOAD));
      snapshot.verify(TrainPropertiesStore::getAll, never());
      store.onServerLoad(loadEvent(ServerLoadEvent.LoadType.STARTUP));
      store.onServerLoad(loadEvent(ServerLoadEvent.LoadType.STARTUP));
      snapshot.verify(TrainPropertiesStore::getAll, times(1));

      assertEquals(
          Optional.of(TrainSpawnTagInitializer.RETIRED_TIMETABLE_TRAIN),
          TrainTagHelper.readTagValue(
              offline, TrainSpawnTagInitializer.TAG_MATERIALIZED_ROLLBACK_PENDING));
      for (var train : List.of(template, called, owned)) {
        assertTrue(
            TrainTagHelper.readTagValue(
                    train, TrainSpawnTagInitializer.TAG_MATERIALIZED_ROLLBACK_PENDING)
                .isEmpty());
      }
      assertEquals(Set.of("called", "owned"), store.read().keySet());
    }
  }

  @Test
  void ambiguousOrManualStockIsNeverSelected() {
    var head = identity("same-name");
    var tail = new LinkedHashSet<>(head);
    var train = TrainTagHelperTest.properties(List.of(head, tail));
    when(train.getTrainName()).thenReturn("same-name");
    assertTrue(TrainCartsTimetableDutyStore.isPreviousTimetableTrain(train));
    for (var key : List.copyOf(head)) {
      tail.remove(key);
      assertFalse(TrainCartsTimetableDutyStore.isPreviousTimetableTrain(train), key);
      tail.add(key);
    }
    for (String invalid :
        List.of(
            "FTA_CALL=",
            "FTA_CALL_EXTRA=admin",
            "FTA_CALL_EXTRA_TYPE=RAPID",
            "FTA_CALL_PLATFORM=2",
            "FTA_CALL_TURNBACK=reserved",
            "FTA_ROUTE_ID=another",
            "FTA_MATERIALIZED_ROLLBACK_PENDING=true",
            "FTA_TRAIN_UID=bad")) {
      train.addTags(invalid);
      assertFalse(TrainCartsTimetableDutyStore.isPreviousTimetableTrain(train), invalid);
      train.removeTags(invalid);
    }
    train.removeTags(DUTY);
    train.addTags("FTA_TIMETABLE_DUTY=token");
    assertFalse(TrainCartsTimetableDutyStore.isPreviousTimetableTrain(train));
    train.removeTags("FTA_TIMETABLE_DUTY=token");
    assertFalse(TrainCartsTimetableDutyStore.isPreviousTimetableTrain(train));
    train.addTags(DUTY);
    when(train.getTrainName()).thenReturn("renamed");
    assertFalse(TrainCartsTimetableDutyStore.isPreviousTimetableTrain(train));
  }

  @Test
  void restoresOfflineVehiclesButRejectsOrphanPropertiesAndRollbackRemnants() {
    var offline = properties("offline", true);
    var orphan = properties("orphan", false);
    var untagged = properties("untagged", true);
    when(untagged.getTags()).thenReturn(Set.of());
    var rollback = properties("rollback", true);
    when(rollback.getTags())
        .thenReturn(
            Set.of(
                TrainCartsTimetableDutyStore.TAG_DUTY + "=token",
                TrainSpawnTagInitializer.TAG_MATERIALIZED_ROLLBACK_PENDING + "=yes"));
    try (var store = mockStatic(TrainPropertiesStore.class)) {
      store
          .when(TrainPropertiesStore::getAll)
          .thenReturn(List.of(offline, orphan, rollback, untagged));
      assertEquals(
          Map.of("offline", "token"), new TrainCartsTimetableDutyStore(ignored -> {}).read());
      store.verify(() -> TrainPropertiesStore.create(anyString()), never());
      Map<String, Optional<String>> existing = new java.util.HashMap<>();
      new TrainCartsTimetableDutyStore(ignored -> {}).forEachExisting(existing::put);
      assertEquals(Map.of("offline", Optional.of("token"), "untagged", Optional.empty()), existing);
      verify(orphan, never()).addTags(any(String[].class));
      verify(orphan, never()).removeTags(any(String[].class));
    }
  }

  /** 账本每变一次就写一次：按车名直接取属性，不把全部列车属性扫一遍。 */
  @Test
  void writeLooksUpTheTrainByNameWithoutScanningAllProperties() {
    var train = properties("Train-A", true);
    when(train.hasTags()).thenReturn(false);
    when(train.getTags()).thenReturn(Set.of());
    try (var store = mockStatic(TrainPropertiesStore.class)) {
      store.when(() -> TrainPropertiesStore.get("Train-A")).thenReturn(train);

      new TrainCartsTimetableDutyStore(ignored -> {}).write("Train-A", Optional.of("token"));

      verify(train).addTags(TrainCartsTimetableDutyStore.TAG_DUTY + "=token");
      store.verify(TrainPropertiesStore::getAll, never());
    }
  }

  /** 名字大小写与属性库不一致时退回到宽松查找；查不到就什么都不写，也不新建属性。 */
  @Test
  void writeFallsBackToRelaxedLookupAndNeverCreatesProperties() {
    var train = properties("Train-A", true);
    when(train.getTags()).thenReturn(Set.of(TrainCartsTimetableDutyStore.TAG_DUTY + "=token"));
    try (var store = mockStatic(TrainPropertiesStore.class)) {
      store.when(() -> TrainPropertiesStore.getRelaxed("train-a")).thenReturn(train);

      new TrainCartsTimetableDutyStore(ignored -> {}).write("train-a", Optional.empty());
      new TrainCartsTimetableDutyStore(ignored -> {}).write("missing", Optional.of("token"));

      verify(train).removeTags(TrainCartsTimetableDutyStore.TAG_DUTY + "=token");
      store.verify(TrainPropertiesStore::getAll, never());
      store.verify(() -> TrainPropertiesStore.create(anyString()), never());
    }
  }

  private static TrainProperties properties(String name, boolean offline) {
    var properties = mock(TrainProperties.class);
    when(properties.getTrainName()).thenReturn(name);
    when(properties.hasTags()).thenReturn(true);
    when(properties.getTags()).thenReturn(Set.of(TrainCartsTimetableDutyStore.TAG_DUTY + "=token"));
    when(properties.getHolder()).thenReturn(null);
    var tc = mock(TrainCarts.class);
    var groups = mock(OfflineGroupManager.class);
    when(properties.getTrainCarts()).thenReturn(tc);
    when(tc.getOfflineGroups()).thenReturn(groups);
    when(groups.contains(name)).thenReturn(offline);
    return properties;
  }
}
