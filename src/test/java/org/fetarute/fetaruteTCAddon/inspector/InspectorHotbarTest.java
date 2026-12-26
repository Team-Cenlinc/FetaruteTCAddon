package org.fetarute.fetaruteTCAddon.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.fetarute.fetaruteTCAddon.drive.inventory.InputSignal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/** 列检快捷栏的按键：点到的实体编号要跟着右键包走，按住时的重发不算新按下。 */
class InspectorHotbarTest {

  private record Press(InspectorHotbar.Button button, int entityId, boolean fresh, long at) {}

  private final UUID id = UUID.randomUUID();
  private final List<Press> pressed = new ArrayList<>();
  private long clientMillis = 10_000L;
  private Player player;
  private final List<Runnable> queue = new ArrayList<>();
  private boolean delayed;
  private int releases;
  private InspectorHotbar hotbar;
  private BukkitScheduler scheduler;

  @BeforeEach
  void setUp() {
    player = mock(Player.class);
    when(player.getUniqueId()).thenReturn(id);
    scheduler = mock(BukkitScheduler.class);
    when(scheduler.runTask(any(Plugin.class), any(Runnable.class)))
        .thenAnswer(
            call -> {
              Runnable action = call.getArgument(1, Runnable.class);
              if (delayed) {
                queue.add(action);
              } else {
                action.run();
              }
              return null;
            });
    hotbar =
        new InspectorHotbar(
            mock(Plugin.class),
            () -> null,
            (who, button, entityId, fresh, at) ->
                pressed.add(new Press(button, entityId, fresh, at)),
            who -> releases++,
            who -> {},
            who -> clientMillis);
    hotbar.startInput(id, InspectorHotbar.Button.HAMMER.slot());
  }

  private void input(InputSignal signal) {
    try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
      hotbar.onInput(player, signal);
    }
  }

  @Test
  void theHitEntityGoesWithItsPacket() {
    hotbar.onUseEntity(player, 42);
    input(InputSignal.USE_ENTITY);
    assertEquals(new Press(InspectorHotbar.Button.HAMMER, 42, true, 10_000L), pressed.get(0));
  }

  @Test
  void usingAirHasNoEntityAndDoesNotReuseTheLastOne() {
    hotbar.onUseEntity(player, 42);
    input(InputSignal.USE_ENTITY);
    clientMillis += 200L;
    input(InputSignal.USE);
    assertEquals(-1, pressed.get(1).entityId());
  }

  @Test
  void holdingIsReportedEveryPacketButOnlyTheFirstIsFresh() {
    input(InputSignal.USE);
    for (int i = 0; i < 5; i++) {
      clientMillis += 200L;
      input(InputSignal.USE);
    }
    assertEquals(6, pressed.size(), "按住的动作靠连续的包判定");
    assertTrue(pressed.get(0).fresh());
    assertTrue(pressed.stream().skip(1).noneMatch(Press::fresh));
    clientMillis += 2_000L;
    input(InputSignal.USE);
    assertTrue(pressed.get(6).fresh(), "隔久了算新按下");
    assertEquals(clientMillis, pressed.get(6).at(), "时刻是收包时客户端时钟的读数");
  }

  @Test
  void emptySlotsPressNothingAndAllowDoors() {
    hotbar.onSelectedSlot(id, 5);
    input(InputSignal.USE);
    assertTrue(pressed.isEmpty());
    assertTrue(hotbar.allowsBlockUse(5));
    assertFalse(hotbar.allowsBlockUse(InspectorHotbar.Button.PROTECT.slot()));
  }

  @Test
  void bunchedToolChangesKeepPacketOrderAndCannotWithdrawProtection() {
    delayed = true;
    try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
      hotbar.onUseEntity(player, 81);
      hotbar.onInput(player, InputSignal.USE_ENTITY);
      hotbar.onInput(player, InputSignal.USE);
      hotbar.onSelectedSlot(id, 1);
      hotbar.onInput(player, InputSignal.USE);
      hotbar.onSelectedSlot(id, 2);
      hotbar.onInput(player, InputSignal.USE);
      hotbar.onSelectedSlot(id, 2);
      hotbar.onSelectedSlot(id, 5);
      assertTrue(hotbar.pending(id));
      assertEquals(6, queue.size());
      queue.forEach(Runnable::run);
      assertFalse(hotbar.pending(id));
      assertEquals(3, releases);
      assertEquals(
          List.of(
              new Press(InspectorHotbar.Button.HAMMER, 81, true, clientMillis),
              new Press(InspectorHotbar.Button.TREAT, -1, false, clientMillis),
              new Press(InspectorHotbar.Button.PROTECT, -1, false, clientMillis)),
          pressed);
    }
  }

  @Test
  void delayedPressDoesNotReachTheNextDuty() {
    delayed = true;
    input(InputSignal.USE);
    hotbar.setMenuOpen(id, 27);
    hotbar.forget(id);
    assertEquals(0, hotbar.menuTopSize(id));
    hotbar.startInput(id, 2);
    queue.forEach(Runnable::run);
    assertFalse(hotbar.pending(id));
    assertTrue(pressed.isEmpty());
  }

  @Test
  void explicitReleaseAllowsAnImmediateNewPress() {
    hotbar.onSelectedSlot(id, 2);
    input(InputSignal.USE);
    input(InputSignal.RELEASE_USE);
    input(InputSignal.USE);
    assertEquals(1, releases);
    assertTrue(pressed.get(1).fresh());
  }

  @Test
  void onlyProtectionLights() {
    InspectorDisplay.View on = new InspectorDisplay.View(true);
    assertTrue(InspectorHotbar.lit(InspectorHotbar.Button.PROTECT, on));
    assertFalse(InspectorHotbar.lit(InspectorHotbar.Button.HAMMER, on));
    assertEquals(
        "inspector/protect_on", InspectorHotbar.modelKey(InspectorHotbar.Button.PROTECT, on));
    assertEquals("inspector/hammer", InspectorHotbar.modelKey(InspectorHotbar.Button.HAMMER, on));
  }
}
