package org.fetarute.fetaruteTCAddon.call;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import com.bergerkiller.bukkit.tc.properties.TrainPropertiesStore;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.company.model.RoutePatternType;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.ExtraOptions;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnTicket;
import org.fetarute.fetaruteTCAddon.storage.TransitTestStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

/** 使用正式仓库和交路缓存验证同一路线的两本书不会相互覆盖。 */
class ExtraRouteBookTest {
  private static RouteStop node(
      UUID id, int seq, String name, RouteStopPassType pass, String action) {
    return new RouteStop(
        id,
        seq,
        Optional.empty(),
        Optional.of(name),
        Optional.empty(),
        pass,
        Optional.of(action).filter(value -> !value.isBlank()));
  }

  private static List<RouteStop> book(UUID id, String station) {
    return List.of(
        node(id, 0, "SURC:D:DEP:1", RouteStopPassType.PASS, "CRET SURC:D:DEP:1"),
        node(id, 1, station, RouteStopPassType.STOP, ""),
        node(id, 2, "SURC:S:B:1", RouteStopPassType.PASS, ""),
        node(id, 3, "SURC:D:END:1", RouteStopPassType.PASS, "DSTY SURC:D:END:1"));
  }

  @Test
  void independentTicketsSurviveRestartAndRetireSeparately(@TempDir Path directory)
      throws Exception {
    try (var db = TransitTestStorage.open(directory);
        var bukkit = mockStatic(Bukkit.class);
        var trains = mockStatic(TrainPropertiesStore.class)) {
      var storage = db.provider();
      var operator = db.operator(db.company("SUR"), "SURC", "#123456");
      var line = db.line(operator, "WS", "WS", "#123456");
      var source = db.route(line, "R1", RoutePatternType.LOCAL, RouteOperationType.OPERATION);
      db.stops(source, new String[] {"STOP", "SURC:S:A:1"}, new String[] {"STOP", "SURC:S:B:1"});
      var original = storage.routeStops().listByRoute(source.id());
      var cache = new RouteDefinitionCache(message -> {});
      cache.reload(storage);
      Instant now = Instant.now();
      var fixture = new CallFixture(now, Map.of());
      when(fixture.plugin.getStorageManager().provider()).thenReturn(Optional.of(storage));
      when(fixture.plugin.getRouteDefinitionCache()).thenReturn(Optional.of(cache));
      var service = new CallService(fixture.plugin);
      var options =
          new ExtraOptions(Optional.of(ExtraOptions.Type.CHARTER), Optional.of("SUR120"), true);
      UUID a = UUID.randomUUID();
      UUID b = UUID.randomUUID();
      var first = book(a, "SURC:S:A:1");
      var second = book(b, "SURC:S:C:1");
      assertEquals(
          CallService.ExtraOutcome.WRONG_DEPOT,
          service
              .addBookExtra(source.id(), "SURC:D:WRONG:1", now, CallService.CONSOLE, options, first)
              .outcome());
      assertTrue(storage.routes().listBookRoutes().isEmpty());
      for (var stops : List.of(first, second)) {
        var issued =
            service.addBookExtra(
                source.id(),
                "SURC:D:DEP:1",
                now.plusSeconds(120),
                CallService.CONSOLE,
                options,
                stops);
        assertEquals(Optional.of(stops.get(0).routeId()), issued.id());
      }
      assertEquals(1, storage.routes().listByLine(line.id()).size());
      // 两张加开单的临时快照都不能出现在编辑器的正式交路目录中。
      var catalog = storage.routes().listCatalog();
      assertEquals(1, catalog.size());
      assertEquals(source.id(), catalog.get(0).routeId());
      assertEquals(2, storage.routes().listBookRoutes().size());
      assertEquals(2, storage.pendingCalls().listAll().size());
      assertTrue(
          storage
              .routes()
              .findByLineAndCode(
                  line.id(), org.fetarute.fetaruteTCAddon.company.model.Route.bookCode(a))
              .isEmpty());
      cache.reload(storage);
      assertEquals(first, cache.listStops(cache.findById(a).orElseThrow().id()));
      assertEquals(second, cache.listStops(cache.findById(b).orElseThrow().id()));
      assertEquals(
          Optional.of(source.id()), cache.findRecord(b).orElseThrow().route().bookSource());
      // 即使现场没有车、内存还没恢复预约，数据库里的预约也必须保护快照。
      var beforeRestore = new CallService(fixture.plugin);
      beforeRestore.sweepBooks();
      beforeRestore.sweepBooks();
      assertEquals(2, storage.routes().listBookRoutes().size());
      assertEquals(2, storage.pendingCalls().listAll().size());
      var restored = new CallService(fixture.plugin);
      restored.restorePending(now);
      var tickets = ArgumentCaptor.forClass(SpawnTicket.class);
      verify(fixture.spawnManager, times(4)).requeue(tickets.capture());
      for (var ticket : tickets.getAllValues()) {
        assertEquals(ticket.id(), ticket.service().routeId());
        assertEquals(options.consist(), ticket.consist());
      }
      when(fixture.assigner.withdraw(a)).thenReturn(true);
      assertEquals(CallService.CancelOutcome.CANCELLED, restored.cancelExtra(a));
      restored.sweepBooks();
      restored.sweepBooks();
      assertTrue(cache.findById(a).isEmpty());
      assertTrue(storage.routeStops().listByRoute(a).isEmpty());
      assertTrue(cache.findById(b).isPresent());
      var train = mock(TrainProperties.class);
      when(train.hasTags()).thenReturn(true);
      when(train.getTags()).thenReturn(java.util.Set.of("FTA_ROUTE_ID=" + b));
      trains.when(TrainPropertiesStore::getAll).thenReturn(List.of(train));
      restored.onDispatched(
          tickets.getAllValues().stream()
              .filter(ticket -> ticket.id().equals(b))
              .findFirst()
              .orElseThrow(),
          "Train-B");
      var running = new CallService(fixture.plugin);
      running.sweepBooks();
      running.sweepBooks();
      assertTrue(cache.findById(b).isPresent());
      trains.when(TrainPropertiesStore::getAll).thenReturn(List.of());
      running.sweepBooks();
      running.sweepBooks();
      assertTrue(storage.routes().listBookRoutes().isEmpty());
      assertEquals(original, storage.routeStops().listByRoute(source.id()));
      assertTrue(cache.findById(source.id()).isPresent());
    }
  }
}
