package org.fetarute.fetaruteTCAddon.integration.tcc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.RemoteServerCommandEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.junit.jupiter.api.Test;

/** 历史回放不发送改轨事件，因此必须在命令执行之前检查已有占用。 */
class TccTrackCommandGuardTest {

  @Test
  void occupiedHistoryReplayIsCancelledBeforeItCanChangeAnyTrack() {
    AtomicBoolean invalidated = new AtomicBoolean();
    TccTrackCommandGuard guard =
        new TccTrackCommandGuard(
            root -> root.equals("tcc"),
            sender -> true,
            () -> true,
            () -> {
              invalidated.set(true);
              return true;
            },
            sender -> {},
            sender -> {});
    PlayerCommandPreprocessEvent event =
        new PlayerCommandPreprocessEvent(mock(Player.class), "/tcc undo 2", Set.of());

    guard.onPlayerCommand(event);

    assertTrue(event.isCancelled(), "有占用时，不能让没有节点事件的 undo 修改轨道");
    assertFalse(invalidated.get(), "被拒绝的历史命令不应使调度图失效");
  }

  @Test
  void unoccupiedHistoryAndReloadInvalidateBeforeExecution() {
    for (String command :
        Set.of(
            "/tcc undo",
            "/tcc redo 2",
            "/tccoasters reload",
            "/tccoasters:tcc load",
            "/tcc smoothness 0.5")) {
      AtomicBoolean invalidated = new AtomicBoolean();
      TccTrackCommandGuard guard =
          new TccTrackCommandGuard(
              root -> Set.of("tcc", "tccoasters", "tccoasters:tcc").contains(root),
              sender -> true,
              () -> false,
              () -> {
                invalidated.set(true);
                return true;
              },
              sender -> {},
              sender -> {});
      PlayerCommandPreprocessEvent event = playerCommand(command);

      guard.onPlayerCommand(event);

      assertFalse(event.isCancelled(), command);
      assertTrue(invalidated.get(), command);
    }
  }

  @Test
  void consoleReloadCannotBypassOccupancyProtection() {
    AtomicBoolean invalidated = new AtomicBoolean();
    TccTrackCommandGuard guard =
        new TccTrackCommandGuard(
            root -> root.equals("tcc"),
            sender -> true,
            () -> true,
            () -> {
              invalidated.set(true);
              return true;
            },
            sender -> {},
            sender -> {});
    try (var bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
      ServerCommandEvent event = new ServerCommandEvent(mock(CommandSender.class), "tcc reload");
      guard.onServerCommand(event);
      assertTrue(event.isCancelled());
      assertFalse(invalidated.get());
      RemoteServerCommandEvent remote =
          new RemoteServerCommandEvent(mock(CommandSender.class), "tcc load");
      guard.onRemoteCommand(remote);
      assertTrue(remote.isCancelled());
      assertFalse(invalidated.get());
    }
  }

  /** 玩家、控制台与 RCON 的存储失败必须同样取消命令，并给出存储原因而非占用原因。 */
  @Test
  void failedInvalidationCancelsEveryCommandSource() {
    AtomicInteger failures = new AtomicInteger();
    TccTrackCommandGuard guard =
        new TccTrackCommandGuard(
            root -> root.equals("tcc"),
            sender -> true,
            () -> false,
            () -> false,
            sender -> {
              throw new AssertionError("本次没有占用，不应报告占用拒绝");
            },
            sender -> failures.incrementAndGet());
    var player = playerCommand("/tcc undo");
    guard.onPlayerCommand(player);
    assertTrue(player.isCancelled());
    try (var bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
      var console = new ServerCommandEvent(mock(CommandSender.class), "tcc reload");
      guard.onServerCommand(console);
      assertTrue(console.isCancelled());
      var remote = new RemoteServerCommandEvent(mock(CommandSender.class), "tcc smoothness 0.5");
      guard.onRemoteCommand(remote);
      assertTrue(remote.isCancelled());
    }
    assertEquals(3, failures.get());
  }

  @Test
  void readOnlyOtherPluginAndUnauthorizedCommandsDoNotInvalidate() {
    AtomicBoolean invalidated = new AtomicBoolean();
    TccTrackCommandGuard guard =
        new TccTrackCommandGuard(
            root -> root.equals("tcc"),
            sender -> true,
            () -> false,
            () -> {
              invalidated.set(true);
              return true;
            },
            sender -> {},
            sender -> {});

    guard.onPlayerCommand(playerCommand("/tcc help"));
    guard.onPlayerCommand(playerCommand("/tcc smoothness"));
    guard.onPlayerCommand(playerCommand("/other undo"));
    PlayerCommandPreprocessEvent cancelled = playerCommand("/tcc undo");
    cancelled.setCancelled(true);
    guard.onPlayerCommand(cancelled);
    TccTrackCommandGuard unauthorized =
        new TccTrackCommandGuard(
            root -> true,
            sender -> false,
            () -> false,
            () -> {
              invalidated.set(true);
              return true;
            },
            sender -> {},
            sender -> {});
    unauthorized.onPlayerCommand(playerCommand("/tcc undo"));

    assertFalse(invalidated.get());
  }

  private static PlayerCommandPreprocessEvent playerCommand(String command) {
    return new PlayerCommandPreprocessEvent(mock(Player.class), command, Set.of());
  }
}
