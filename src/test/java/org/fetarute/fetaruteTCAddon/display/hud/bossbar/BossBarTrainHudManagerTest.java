package org.fetarute.fetaruteTCAddon.display.hud.bossbar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.same;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.UUID;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.display.hud.TrainHudContextResolver;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class BossBarTrainHudManagerTest {
  @Test
  void refreshedDestinationUsesOneBarUntilDismount() {
    Player player = mock(Player.class);
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    var resolver = mock(TrainHudContextResolver.class);
    var manager = new BossBarTrainHudManager(null, null, resolver, null, null, null);
    manager.updateBar(player, Component.text("A"), 0f, BossBar.Color.BLUE);
    manager.updateBar(player, Component.text("B"), 1f, BossBar.Color.BLUE);
    manager.clear(player);
    manager.clear(player);
    var bar = ArgumentCaptor.forClass(BossBar.class);
    verify(player).showBossBar(bar.capture());
    assertEquals(Component.text("B"), bar.getValue().name());
    verify(player).hideBossBar(same(bar.getValue()));
  }
}
