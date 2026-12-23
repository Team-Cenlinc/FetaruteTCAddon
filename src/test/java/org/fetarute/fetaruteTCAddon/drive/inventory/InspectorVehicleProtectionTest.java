package org.fetarute.fetaruteTCAddon.drive.inventory;

import static org.mockito.Mockito.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.vehicle.VehicleDamageEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.plugin.Plugin;
import org.fetarute.fetaruteTCAddon.drive.session.DriveSessionManager;
import org.junit.jupiter.api.Test;

/** 列检贴车操作的事件保护，覆盖附件转发攻击、直接销毁、下岗与正常回收。 */
class InspectorVehicleProtectionTest {
  private final DriveSessionManager manager = mock(DriveSessionManager.class);
  private final DriveListener listener = new DriveListener(mock(Plugin.class), manager);
  private final Player player = mock(Player.class);
  private final UUID id = UUID.randomUUID();

  @Test
  void everyStageBlocksTheInspectorWithoutCheckingSlotOrVehicle() {
    when(player.getUniqueId()).thenReturn(id);
    when(manager.isInspecting(id)).thenReturn(true);
    when(manager.isProtected(id)).thenReturn(true);
    var attack = mock(PrePlayerAttackEntityEvent.class);
    when(attack.getPlayer()).thenReturn(player);
    listener.onPreAttack(attack);
    verify(attack).setCancelled(true);
    var damage = mock(EntityDamageByEntityEvent.class);
    when(damage.getDamager()).thenReturn(player);
    listener.onAttack(damage);
    verify(damage).setCancelled(true);
    var vehicle = mock(VehicleDamageEvent.class);
    when(vehicle.getAttacker()).thenReturn(player);
    listener.onVehicleDamage(vehicle);
    verify(vehicle).setCancelled(true);
    var destroy = mock(VehicleDestroyEvent.class);
    when(destroy.getAttacker()).thenReturn(player);
    listener.onVehicleDestroy(destroy);
    verify(destroy).setCancelled(true);
    verify(player, never()).getInventory();
  }

  @Test
  void offDutyPlayersAndAutomaticRemovalAreUnaffected() {
    when(player.getUniqueId()).thenReturn(id);
    var attack = mock(PrePlayerAttackEntityEvent.class);
    when(attack.getPlayer()).thenReturn(player);
    listener.onPreAttack(attack);
    verify(attack, never()).setCancelled(anyBoolean());
    var destroy = mock(VehicleDestroyEvent.class);
    when(destroy.getAttacker()).thenReturn(player).thenReturn(null);
    listener.onVehicleDestroy(destroy);
    listener.onVehicleDestroy(destroy);
    verify(destroy, never()).setCancelled(anyBoolean());
  }
}
