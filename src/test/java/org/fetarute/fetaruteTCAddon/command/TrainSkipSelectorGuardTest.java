package org.fetarute.fetaruteTCAddon.command;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Arrays;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.RemoteServerCommandEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 选择器在 Cloud 解析前已经展开，必须验证原始 Bukkit 事件入口。 */
class TrainSkipSelectorGuardTest {
  @ParameterizedTest
  @ValueSource(
      strings = {
        "/fta train unskip @train[distance=..1000]",
        "fta train skip \"@train[name=*]\"",
        "/FetaruteTCAddon:fta  TRAIN  SKIP @ptrain[name=Test]",
        "minecraft:execute as @a run fta train skip @train",
        "/return run fta train unskip @train[name=A]"
      })
  void rejectsBeforeExpansion(String raw) {
    assertTrue(TrainSkipSelectorGuard.rejects(raw));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/fta train skip \"Learner 1\"",
        "fta train unskip E2",
        "fta train config list @train[name=*]",
        "/say run fta train skip @train[name=*]",
        "/another:fta train skip @train[name=*]"
      })
  void unrelatedSelectorsAndLiteralTrainsStillWork(String raw) {
    assertFalse(TrainSkipSelectorGuard.rejects(raw));
  }

  @Test
  void rawPlayerConsoleAndRemoteCommandsAreCancelledOnce() throws Exception {
    var plugin = mock(FetaruteTCAddon.class);
    var locale = mock(LocaleManager.class);
    when(plugin.getLocaleManager()).thenReturn(locale);
    Component warning = Component.text("single");
    when(locale.component("command.train.skip.single")).thenReturn(warning);
    var sender = mock(Player.class);
    when(sender.hasPermission(FtaTrainCommand.SKIP_PERMISSION)).thenReturn(true);
    var guard = new TrainSkipSelectorGuard();
    String command = "fta train unskip @train[distance=..1000]";
    try (var bukkit = mockStatic(org.bukkit.Bukkit.class)) {
      bukkit.when(org.bukkit.Bukkit::isPrimaryThread).thenReturn(true);
      guard.register(plugin);
      for (var event :
          java.util.List.<org.bukkit.event.Event>of(
              new PlayerCommandPreprocessEvent(sender, "/" + command, java.util.Set.of()),
              new ServerCommandEvent(sender, command),
              new RemoteServerCommandEvent(sender, command))) {
        var listeners =
            Arrays.stream(event.getHandlers().getRegisteredListeners())
                .filter(listener -> listener.getListener() == guard)
                .toList();
        assertEquals(1, listeners.size());
        var handler = listeners.get(0);
        assertEquals(org.bukkit.event.EventPriority.LOWEST, handler.getPriority());
        handler.callEvent(event);
        assertTrue(((org.bukkit.event.Cancellable) event).isCancelled());
        handler.callEvent(event);
      }
      verify(sender, times(3)).sendMessage(warning);
    } finally {
      HandlerList.unregisterAll(guard);
    }
  }
}
