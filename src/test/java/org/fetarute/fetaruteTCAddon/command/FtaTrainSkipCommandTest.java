package org.fetarute.fetaruteTCAddon.command;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SignallerTrainDesk;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SignallerTrainDesk.Skip;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SignallerTrainDesk.SkipRefusal;
import org.fetarute.fetaruteTCAddon.signaller.SignallerService;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.execution.ExecutionCoordinator;
import org.incendo.cloud.internal.CommandRegistrationHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** 从 Cloud 实际解析玩家或控制台输入，核对权限、车名与信号楼共享的越站状态。 */
class FtaTrainSkipCommandTest {
  private static final NodeId STOP = NodeId.of("SURC:S:ABC:1");
  private static final String TRAIN = "T1";
  private final CommandSender sender = mock(CommandSender.class);
  private final LocaleManager locale = mock(LocaleManager.class);
  private final SignallerTrainDesk desk = mock(SignallerTrainDesk.class);
  private final CommandManager<CommandSender> manager =
      new CommandManager<>(
          ExecutionCoordinator.simpleCoordinator(),
          CommandRegistrationHandler.nullCommandRegistrationHandler()) {
        @Override
        public boolean hasPermission(CommandSender who, String permission) {
          return who.hasPermission(permission);
        }
      };

  @BeforeEach
  void register() {
    var plugin = mock(FetaruteTCAddon.class);
    var service = mock(SignallerService.class);
    when(plugin.getLocaleManager()).thenReturn(locale);
    when(plugin.getSignallerService()).thenReturn(Optional.of(service));
    when(service.trainDesk()).thenReturn(desk);
    when(sender.hasPermission("fetarute.train.skip")).thenReturn(true);
    when(locale.component(anyString(), anyMap())).thenReturn(Component.empty());
    when(locale.component(anyString())).thenReturn(Component.empty());
    when(locale.text(anyString())).thenAnswer(call -> call.getArgument(0));
    when(desk.activeTrainName("Learner 1")).thenReturn(Optional.of(TRAIN));
    when(desk.scene(TRAIN)).thenReturn(new SignallerTrainDesk.Scene(false, false, false));
    new FtaTrainCommand(plugin).register(manager);
  }

  private void run(String args) {
    manager.commandExecutor().executeCommand(sender, "fta train " + args).join();
  }

  @Test
  void activeTrainingCarUsesLogicalNameWithoutADelayOrAnOccupiedBox() {
    when(desk.skip(TRAIN)).thenReturn(Optional.of(new Skip(STOP, false, Optional.empty())));
    run("skip \"Learner 1\"");
    verify(desk).orderSkip(TRAIN, SignallerTrainDesk.SkipSource.ADMIN);
    verify(locale)
        .component("command.train.skip.ordered", Map.of("train", TRAIN, "station", STOP.value()));
    when(desk.skip(TRAIN)).thenReturn(Optional.of(new Skip(STOP, true, Optional.empty())));
    run("skip \"Learner 1\"");
    verify(locale)
        .component("command.train.skip.already", Map.of("train", TRAIN, "station", STOP.value()));
    verify(desk, never()).revokeSkip(anyString(), any());
    verify(desk).orderSkip(TRAIN, SignallerTrainDesk.SkipSource.ADMIN);
  }

  @Test
  void canRevokeExistingSignalboxOrderButNeverToggle() {
    when(desk.skip(TRAIN))
        .thenReturn(Optional.of(new Skip(STOP, true, Optional.of(SkipRefusal.CREW_BOARDING))));
    run("unskip \"Learner 1\"");
    verify(locale)
        .component("command.train.skip.revoked", Map.of("train", TRAIN, "station", STOP.value()));
    when(desk.skip(TRAIN)).thenReturn(Optional.of(new Skip(STOP, false, Optional.empty())));
    run("unskip \"Learner 1\"");
    verify(desk).revokeSkip(TRAIN, SignallerTrainDesk.SkipSource.ADMIN);
    verify(desk, never()).orderSkip(anyString(), any());
    verify(locale).component("command.train.skip.none", Map.of("train", TRAIN));
  }

  @Test
  void brakingLockCannotBeOverriddenWhenRevoking() {
    when(desk.skip(TRAIN)).thenReturn(Optional.of(new Skip(STOP, true, Optional.empty())));
    when(desk.revokeSkip(TRAIN, SignallerTrainDesk.SkipSource.ADMIN))
        .thenReturn(Optional.of(SkipRefusal.BRAKING));
    run("unskip \"Learner 1\"");
    verify(locale).text("pids.board.signalbox.notice.skip-braking");
    verify(locale, never()).component(eq("command.train.skip.revoked"), anyMap());
  }

  @ParameterizedTest
  @EnumSource(SkipRefusal.class)
  void refusesProtectedStops(SkipRefusal reason) {
    when(desk.skip(TRAIN)).thenReturn(Optional.of(new Skip(STOP, false, Optional.of(reason))));
    run("skip \"Learner 1\"");
    verify(desk, never()).orderSkip(anyString(), any());
    verify(locale).component(eq("command.train.skip.refused"), anyMap());
  }

  @Test
  void noStopOrCoupledTrainIsNotOrdered() {
    run("skip \"Learner 1\"");
    verify(locale).text("pids.board.signalbox.notice.skip-no-stop");
    when(desk.skip(TRAIN)).thenReturn(Optional.of(new Skip(STOP, false, Optional.empty())));
    when(desk.scene(TRAIN)).thenReturn(new SignallerTrainDesk.Scene(false, false, true));
    run("skip \"Learner 1\"");
    verify(locale).text("pids.board.signalbox.notice.skip-coupled");
    verify(desk, never()).orderSkip(anyString(), any());
  }

  @Test
  void missingOrMultipleTrainsCannotChangeOrders() {
    run("skip \"@train[name=*]\"");
    verify(locale).component("command.train.skip.single");
    run("unskip missing");
    verify(locale).component("command.train.skip.not-found", Map.of("train", "missing"));
    verify(desk, never()).skip(anyString());
  }

  @Test
  void requiresDedicatedPermissionForBothActions() {
    when(sender.hasPermission("fetarute.train.skip")).thenReturn(false);
    when(sender.hasPermission("fetarute.train.debug")).thenReturn(true);
    when(sender.hasPermission("fetarute.train.config")).thenReturn(true);
    for (String cmd : new String[] {"skip T1", "unskip T1"}) {
      assertThrows(CompletionException.class, () -> run(cmd));
    }
    verifyNoInteractions(desk);
  }

  @Test
  void noticesExistInBothLocales() throws Exception {
    for (String localeName : new String[] {"zh_CN", "en_US"}) {
      var yaml = new YamlConfiguration();
      try (var stream = getClass().getResourceAsStream("/lang/" + localeName + ".yml")) {
        yaml.loadFromString(
            new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
      }
      for (SkipRefusal refusal : SkipRefusal.values()) {
        String key =
            "pids.board.signalbox.notice.skip-"
                + refusal.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
        assertTrue(yaml.isString(key), key);
      }
      assertTrue(yaml.isString("pids.board.signalbox.notice.skip-coupled"));
      for (String status :
          new String[] {
            "single", "not-found", "ordered", "revoked", "none", "already", "refused"
          }) {
        assertTrue(yaml.isString("command.train.skip." + status), status);
      }
    }
  }
}
