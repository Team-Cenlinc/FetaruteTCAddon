package org.fetarute.fetaruteTCAddon.integration.tcc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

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

  /** execute/return 转交的 TCC 命令同样先查占用：命名空间写法、多层嵌套、叫 run 的玩家名都绕不过去。 */
  @Test
  void redirectedHistoryReplayIsCheckedLikeADirectCommand() {
    AtomicInteger invalidated = new AtomicInteger();
    TccTrackCommandGuard guard =
        new TccTrackCommandGuard(
            root -> Set.of("tcc", "tccoasters", "tccoasters:tcc").contains(root),
            sender -> true,
            () -> true,
            () -> {
              invalidated.incrementAndGet();
              return true;
            },
            sender -> {},
            sender -> {});
    for (String command :
        Set.of(
            "/execute as @s run tcc undo",
            "/minecraft:execute at @p run tcc reload",
            "/EXECUTE as @a at @s run execute positioned ~ ~ ~ run tccoasters:tcc smoothness 0.5",
            "/execute as run run tcc redo",
            "/return run tccoasters load")) {
      PlayerCommandPreprocessEvent event = playerCommand(command);
      guard.onPlayerCommand(event);
      assertTrue(event.isCancelled(), command);
    }
    try (var bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
      CommandSender consoleSender = mock(CommandSender.class);
      when(consoleSender.hasPermission(anyString())).thenReturn(true);
      ServerCommandEvent console = new ServerCommandEvent(consoleSender, "execute run tcc load");
      guard.onServerCommand(console);
      assertTrue(console.isCancelled());
    }
    assertEquals(0, invalidated.get(), "被拒绝的命令不应使调度图失效");
  }

  /** 转交的是只读命令、别的命令，或 run 出现在非转交命令的参数里：不拦也不使图失效；用不了 execute 的发送者照旧放行。 */
  @Test
  void redirectedReadOnlyAndNonRedirectingCommandsDoNotInvalidate() {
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
    for (String command :
        Set.of(
            "/execute run tcc smoothness",
            "/execute as @s run say tcc undo",
            "/execute run other undo",
            "/msg bob run tcc undo",
            "/execute run")) {
      PlayerCommandPreprocessEvent event = playerCommand(command);
      guard.onPlayerCommand(event);
      assertFalse(event.isCancelled(), command);
    }
    TccTrackCommandGuard unauthorized =
        new TccTrackCommandGuard(
            root -> root.equals("tcc"),
            sender -> false,
            () -> true,
            () -> {
              invalidated.set(true);
              return true;
            },
            sender -> {},
            sender -> {});
    PlayerCommandPreprocessEvent event =
        new PlayerCommandPreprocessEvent(mock(Player.class), "/execute run tcc undo", Set.of());
    unauthorized.onPlayerCommand(event);

    assertFalse(event.isCancelled());
    assertFalse(invalidated.get());
  }

  /** execute as 别人时 TCC 按被指定的人判权限：能用 execute 的发送者转交的改轨命令照判，不看他自己的 TCC 权限。 */
  @Test
  void redirectingSenderWithoutTccPermissionIsStillChecked() {
    AtomicBoolean invalidated = new AtomicBoolean();
    TccTrackCommandGuard guard =
        new TccTrackCommandGuard(
            root -> root.equals("tcc"),
            sender -> false,
            () -> true,
            () -> {
              invalidated.set(true);
              return true;
            },
            sender -> {},
            sender -> {});

    PlayerCommandPreprocessEvent redirected = playerCommand("/execute as Steve run tcc undo");
    guard.onPlayerCommand(redirected);
    PlayerCommandPreprocessEvent direct = playerCommand("/tcc undo");
    guard.onPlayerCommand(direct);

    assertTrue(redirected.isCancelled(), "转交的改轨命令照判占用");
    assertFalse(direct.isCancelled(), "直接写的命令仍按发送者的 TCC 权限");
    assertFalse(invalidated.get());
  }

  /** 发送者能用 execute 等原版转交命令。 */
  private static PlayerCommandPreprocessEvent playerCommand(String command) {
    Player player = mock(Player.class);
    when(player.hasPermission(anyString())).thenReturn(true);
    return new PlayerCommandPreprocessEvent(player, command, Set.of());
  }
}
