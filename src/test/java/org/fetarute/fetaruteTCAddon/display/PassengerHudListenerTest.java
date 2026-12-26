package org.fetarute.fetaruteTCAddon.display;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.fetarute.fetaruteTCAddon.api.event.DriveSessionEndedEvent;
import org.fetarute.fetaruteTCAddon.api.event.GuardDutyEndedEvent;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PassengerHudListenerTest {
  private final Plugin plugin = mock(Plugin.class);
  private final Player player = mock(Player.class);
  private final List<Player> cleared = new ArrayList<>();
  private boolean aboard = true;
  private final PassengerHudListener listener =
      new PassengerHudListener(plugin, p -> aboard, cleared::add);

  private Runnable dismount() {
    var scheduler = mock(BukkitScheduler.class);
    when(player.isOnline()).thenReturn(true);
    try (var bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
      listener.onDismount(new EntityDismountEvent(player, mock(Entity.class)));
      var task = ArgumentCaptor.forClass(Runnable.class);
      verify(scheduler).runTask(eq(plugin), task.capture());
      return task.getValue();
    }
  }

  @Test
  void clearsOnNextTickWithoutWaitingForTemplateRefresh() {
    Runnable next = dismount();
    assertTrue(cleared.isEmpty());
    aboard = false;
    next.run();
    assertEquals(List.of(player), cleared);
  }

  @Test
  void preservesNewRideAndIgnoresDisconnectedPlayer() {
    aboard = false;
    Runnable next = dismount();
    aboard = true;
    next.run();
    next = dismount();
    aboard = false;
    when(player.isOnline()).thenReturn(false);
    next.run();
    assertTrue(cleared.isEmpty());
  }

  @Test
  void dutyEndClearsOnlyAfterActuallyLeavingTrain() {
    UUID id = UUID.randomUUID();
    when(player.isOnline()).thenReturn(true);
    var guard = new GuardDutyEndedEvent(id, "T1", "COMMAND", Optional.empty());
    var driver = new DriveSessionEndedEvent(id, "T1", true, "COMMAND", Optional.empty());
    try (var bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
      listener.onGuardEnd(guard);
      listener.onDriverEnd(driver);
      assertTrue(cleared.isEmpty());
      aboard = false;
      listener.onGuardEnd(guard);
      listener.onDriverEnd(driver);
      assertEquals(List.of(player, player), cleared);
    }
  }
}
