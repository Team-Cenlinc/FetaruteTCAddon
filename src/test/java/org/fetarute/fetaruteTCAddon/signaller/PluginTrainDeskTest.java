package org.fetarute.fetaruteTCAddon.signaller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;

import com.bergerkiller.bukkit.tc.actions.Action;
import com.bergerkiller.bukkit.tc.actions.WaitAction;
import java.util.List;
import java.util.Optional;
import org.bukkit.configuration.file.YamlConfiguration;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SignallerTrainDesk.SkipRefusal;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SignallerTrainDesk.SkipSource;
import org.junit.jupiter.api.Test;

/** 验证越站令的失败反馈和取消车次前的停稳判定。 */
class PluginTrainDeskTest {

  @Test
  void unavailableDispatchCannotConfirmAnOrderOrRevocation() {
    var desk = new PluginTrainDesk(mock(FetaruteTCAddon.class), null);
    assertEquals(Optional.of(SkipRefusal.NO_STOP), desk.orderSkip("T1", SkipSource.SIGNAL_BOX));
    assertEquals(Optional.of(SkipRefusal.NO_STOP), desk.revokeSkip("T1", SkipSource.SIGNAL_BOX));
  }

  @Test
  void manualOrdersDoNotClaimDelayOrSignalBoxInEitherLocale() throws Exception {
    for (String locale : List.of("zh_CN", "en_US")) {
      var yaml = new YamlConfiguration();
      try (var in = getClass().getResourceAsStream("/lang/" + locale + ".yml")) {
        yaml.loadFromString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
      }
      for (boolean revoke : List.of(false, true)) {
        for (String key :
            List.of(
                PluginTrainDesk.cabinChatKey(SkipSource.ADMIN, revoke),
                PluginTrainDesk.driverNoticeKey(SkipSource.ADMIN, revoke))) {
          String text = java.util.Objects.requireNonNull(yaml.getString(key), key);
          assertTrue(text.contains("<station>"), key);
          assertFalse(text.matches("(?i).*(晚点|delay|信号楼|signal box).*"), key);
        }
      }
      assertEquals(
          "signaller.skip.cabin.ordered-chat",
          PluginTrainDesk.cabinChatKey(SkipSource.SIGNAL_BOX, false));
      assertEquals(
          "signaller.skip.driver.restored",
          PluginTrainDesk.driverNoticeKey(SkipSource.SIGNAL_BOX, true));
    }
  }

  /** TrainCarts 的等待动作：WaitAction 是接口，排在队列里的是实现它的 Action。 */
  private static Action waiting() {
    return mock(Action.class, withSettings().extraInterfaces(WaitAction.class));
  }

  @Test
  void aTrainIsSettledWhenStillAndOnlyWaiting() {
    assertTrue(PluginTrainDesk.settled(false, List.of()));
    assertTrue(PluginTrainDesk.settled(false, List.of(waiting())));
    assertFalse(PluginTrainDesk.settled(true, List.of()), "在动");
    assertFalse(PluginTrainDesk.settled(false, List.of(mock(Action.class))), "排着别的动作，车还要动");
  }

  /** 人工驾驶的车停在站台上：驾驶动作一直挂着，也算停稳（驾驶动作怎么认见 DriveSessionManager#isDriveAction）。 */
  @Test
  void theManualDriveActionDoesNotCountAsMoving() {
    Action drive = mock(Action.class);

    assertTrue(PluginTrainDesk.settled(false, List.of(drive), action -> action == drive));
    assertFalse(PluginTrainDesk.settled(false, List.of(drive), action -> false));
  }
}
