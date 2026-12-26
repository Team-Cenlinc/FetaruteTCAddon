package org.fetarute.fetaruteTCAddon.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.model.Company;
import org.fetarute.fetaruteTCAddon.company.model.Line;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.company.model.Route;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.company.model.RoutePatternType;
import org.fetarute.fetaruteTCAddon.drive.license.LicenseService;
import org.fetarute.fetaruteTCAddon.storage.StorageManager;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.execution.ExecutionCoordinator;
import org.incendo.cloud.internal.CommandRegistrationHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

/** 通过 Cloud 的实际玩家命令验证训练开关的作用域、持久化和缓存刷新。 */
class FtaRouteTrainingCommandTest {
  private final FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
  private final Player sender = mock(Player.class);
  private final LocaleManager locale = mock(LocaleManager.class);
  private final StorageProvider provider = mock(StorageProvider.class, RETURNS_DEEP_STUBS);
  private final Operator operator = mock(Operator.class);
  private final Line line = mock(Line.class);
  private final CommandManager<CommandSender> manager =
      new CommandManager<>(
          ExecutionCoordinator.simpleCoordinator(),
          CommandRegistrationHandler.nullCommandRegistrationHandler()) {
        @Override
        public boolean hasPermission(CommandSender who, String permission) {
          return true;
        }
      };

  @BeforeEach
  void register() {
    when(plugin.getName()).thenReturn("FetaruteTCAddon");
    when(plugin.namespace()).thenReturn("fetarutetcaddon");
    var storage = mock(StorageManager.class);
    when(plugin.getStorageManager()).thenReturn(storage);
    when(storage.isReady()).thenReturn(true);
    when(storage.provider()).thenReturn(Optional.of(provider));
    when(plugin.getLocaleManager()).thenReturn(locale);
    when(locale.component(anyString(), anyMap())).thenReturn(Component.empty());
    when(locale.component(anyString())).thenReturn(Component.empty());
    when(locale.text(anyString())).thenAnswer(call -> call.getArgument(0));
    when(sender.hasPermission("fetarute.admin")).thenReturn(true);
    Company company = mock(Company.class);
    when(company.id()).thenReturn(UUID.randomUUID());
    when(company.code()).thenReturn("FTAS");
    when(operator.id()).thenReturn(UUID.randomUUID());
    when(operator.code()).thenReturn("SURN");
    when(line.id()).thenReturn(UUID.randomUUID());
    when(line.code()).thenReturn("TEST");
    when(provider.companies().findByCode("FTAS")).thenReturn(Optional.of(company));
    when(provider.operators().findByCompanyAndCode(company.id(), "SURN"))
        .thenReturn(Optional.of(operator));
    when(provider.lines().findByOperatorAndCode(operator.id(), "TEST"))
        .thenReturn(Optional.of(line));
    new FtaRouteCommand(plugin).register(manager);
  }

  private Route route(UUID lineId, String code) {
    return new Route(
        UUID.randomUUID(),
        code,
        lineId,
        "训练场",
        Optional.empty(),
        RoutePatternType.LOCAL,
        RouteOperationType.OPERATION,
        Optional.empty(),
        Optional.empty(),
        Map.of("spawn_enabled", false),
        Instant.EPOCH,
        Instant.EPOCH);
  }

  private void set(String args) {
    manager.commandExecutor().executeCommand(sender, "fta route set FTAS SURN TEST " + args).join();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void persistsExplicitFlagWithoutEnablingScheduledSpawns(boolean enabled) {
    Route original = route(line.id(), "T1");
    when(provider.routes().findByLineAndCode(line.id(), "T1")).thenReturn(Optional.of(original));
    set("T1 --training " + enabled);
    var saved = ArgumentCaptor.forClass(Route.class);
    verify(provider.routes()).save(saved.capture());
    assertEquals(original.id(), saved.getValue().id());
    assertEquals(Map.of("training", enabled, "spawn_enabled", false), saved.getValue().metadata());
    verify(plugin).refreshRouteDefinition(provider, operator, line, saved.getValue());
  }

  @Test
  void wildcardOnlyChangesMatchingRoutes() {
    var routes = List.of(route(line.id(), "T1"), route(line.id(), "T2"), route(line.id(), "S1"));
    when(provider.routes().listByLine(line.id())).thenReturn(routes);
    set("T* --training true");
    var saved = ArgumentCaptor.forClass(Route.class);
    verify(provider.routes(), times(2)).save(saved.capture());
    assertEquals(
        List.of("T1", "T2"), saved.getAllValues().stream().map(Route::code).sorted().toList());
    for (Route updated : saved.getAllValues()) {
      assertEquals(true, updated.metadata().get("training"));
      verify(plugin).refreshRouteDefinition(provider, operator, line, updated);
    }
  }

  @Test
  void invalidFlagDoesNotPartiallyApplyBatch() {
    set("* --training bad --spawn-enabled true");
    verify(locale).component("command.common.invalid-boolean", Map.of("value", "bad"));
    verify(provider.routes(), never()).save(any());
  }

  @Test
  void cannotChangeAnotherLinesRouteByUuid() {
    Route foreign = route(UUID.randomUUID(), "OTHER");
    when(provider.routes().findById(foreign.id())).thenReturn(Optional.of(foreign));
    set(foreign.id() + " --training true");
    verify(provider.routes(), never()).save(any());
  }

  @Test
  void cannotSelectAnotherOperatorsLineByUuid() {
    var foreign = mock(Line.class);
    when(foreign.id()).thenReturn(UUID.randomUUID());
    when(foreign.operatorId()).thenReturn(UUID.randomUUID());
    when(provider.lines().findById(foreign.id())).thenReturn(Optional.of(foreign));
    Route target = route(foreign.id(), "T1");
    when(provider.routes().findByLineAndCode(foreign.id(), "T1")).thenReturn(Optional.of(target));
    manager
        .commandExecutor()
        .executeCommand(sender, "fta route set FTAS SURN " + foreign.id() + " T1 --training true")
        .join();
    verify(provider.routes(), never()).save(any());
  }

  @Test
  void listsOnlyAvailableRoutesAndExplainsEmptyList() {
    var service = mock(LicenseService.class, RETURNS_DEEP_STUBS);
    when(plugin.getLicenseService()).thenReturn(service);
    when(service.trainingFleet().routes())
        .thenReturn(List.of("SURN:TEST:T1"))
        .thenReturn(List.of());
    new FtaLicenseCommand(plugin).register(manager);
    manager.commandExecutor().executeCommand(sender, "fta license training list").join();
    verify(locale).component("drive.license.train.list", Map.of("routes", "SURN:TEST:T1"));
    manager.commandExecutor().executeCommand(sender, "fta license training list").join();
    verify(locale).component("drive.license.train.empty");
  }
}
