package org.fetarute.fetaruteTCAddon.command;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.call.CallService;
import org.fetarute.fetaruteTCAddon.company.model.Route;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.company.model.RoutePatternType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.ExtraOptions;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 无表线路不写 {@code --extra} 时按加开处理；调度未接管出车时留给调用方直接生成。 */
class FtaDepotCommandUntimetabledSpawnTest {

  private static final NodeId DEPOT = NodeId.of("SURN:D:AAA:1");
  private static final Component ISSUED = Component.text("issued");
  private static final Component PATTERN_IGNORED = Component.text("pattern-ignored");

  private final FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
  private final CallService calls = mock(CallService.class);
  private final RuntimeDispatchService dispatch = mock(RuntimeDispatchService.class);
  private final LocaleManager locale = mock(LocaleManager.class);
  private final CommandSender sender = mock(CommandSender.class);
  private final Route route =
      new Route(
          UUID.randomUUID(),
          "switcher2",
          UUID.randomUUID(),
          "道岔测试",
          Optional.empty(),
          RoutePatternType.LOCAL,
          RouteOperationType.OPERATION,
          Optional.empty(),
          Optional.empty(),
          Map.of(),
          Instant.EPOCH,
          Instant.EPOCH);
  private final FtaDepotCommand command = new FtaDepotCommand(plugin);

  @BeforeEach
  void setUp() {
    when(plugin.getCallService()).thenReturn(Optional.of(calls));
    when(locale.component(eq("command.depot.extra.issued-now"), anyMap())).thenReturn(ISSUED);
    when(locale.component("command.depot.extra.pattern-ignored")).thenReturn(PATTERN_IGNORED);
    when(calls.addExtra(
            eq(route.id()),
            eq(DEPOT.value()),
            any(),
            eq(CallService.CONSOLE),
            eq(ExtraOptions.DEFAULT)))
        .thenReturn(
            new CallService.ExtraResult(
                CallService.ExtraOutcome.ISSUED,
                Optional.of(UUID.randomUUID()),
                Optional.of(DEPOT.value())));
  }

  @Test
  void issuesAnExtraDepartingNowWhenDispatchOwnsSpawning() {
    dispatchOwnsSpawning(true);

    assertTrue(command.issueExtraForUntimetabledLine(sender, locale, route, DEPOT, false));

    verify(calls)
        .addExtra(
            eq(route.id()),
            eq(DEPOT.value()),
            any(),
            eq(CallService.CONSOLE),
            eq(ExtraOptions.DEFAULT));
    verify(sender).sendMessage(ISSUED);
    verify(sender, never()).sendMessage(PATTERN_IGNORED);
  }

  @Test
  void saysThePatternFlagIsIgnoredLikeAnExplicitExtra() {
    dispatchOwnsSpawning(true);

    assertTrue(command.issueExtraForUntimetabledLine(sender, locale, route, DEPOT, true));

    verify(sender).sendMessage(PATTERN_IGNORED);
  }

  @Test
  void leavesTheSpawnToTheCallerWhenDispatchDoesNotOwnSpawning() {
    dispatchOwnsSpawning(false);

    assertFalse(command.issueExtraForUntimetabledLine(sender, locale, route, DEPOT, false));

    verifyNoInteractions(calls, sender);
  }

  @Test
  void leavesTheSpawnToTheCallerWithoutDispatch() {
    when(plugin.getRuntimeDispatchService()).thenReturn(Optional.empty());

    assertFalse(command.issueExtraForUntimetabledLine(sender, locale, route, DEPOT, false));

    verifyNoInteractions(calls, sender);
  }

  private void dispatchOwnsSpawning(boolean owns) {
    when(plugin.getRuntimeDispatchService()).thenReturn(Optional.of(dispatch));
    when(dispatch.requiresCoordinatedMaterializedSpawn()).thenReturn(owns);
  }
}
