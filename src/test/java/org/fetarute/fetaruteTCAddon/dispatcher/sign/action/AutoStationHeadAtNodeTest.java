package org.fetarute.fetaruteTCAddon.dispatcher.sign.action;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import com.bergerkiller.bukkit.tc.signactions.SignActionType;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchService;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeStorageSynchronizer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** TCC 车站牌子等车头走到节点才开始进站。存储管理器是进站流程读的第一样东西，读没读它就知道进没进流程。 */
class AutoStationHeadAtNodeTest {

  private final FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
  private final RuntimeDispatchService dispatch =
      mock(RuntimeDispatchService.class, RETURNS_DEEP_STUBS);
  private final SignActionEvent info = mock(SignActionEvent.class);
  private final List<Runnable> deferred = new ArrayList<>();
  private AutoStationSignAction action;

  @BeforeEach
  void setUp() {
    action =
        new AutoStationSignAction(
            plugin,
            mock(SignNodeRegistry.class),
            message -> {},
            null,
            SignNodeStorageSynchronizer.noop());
    when(plugin.getRuntimeDispatchService()).thenReturn(Optional.of(dispatch));
    when(dispatch.coupling().operations().inProgress()).thenReturn(false);
    when(info.isAction(SignActionType.GROUP_ENTER)).thenReturn(true);
    when(info.hasGroup()).thenReturn(true);
  }

  @Test
  void aDeferredStationStartsOnlyWhenTheHeadArrives() {
    when(dispatch.whenHeadAtNode(eq(info), any()))
        .thenAnswer(
            call -> {
              deferred.add(call.getArgument(1));
              return true;
            });

    action.execute(info);

    verify(plugin, never()).getStorageManager();
    assertEquals(1, deferred.size());

    deferred.get(0).run();

    verify(plugin, times(1)).getStorageManager();
  }

  /** 普通牌子不用等：当场进流程。 */
  @Test
  void anOrdinaryStationStartsRightAway() {
    when(dispatch.whenHeadAtNode(eq(info), any())).thenReturn(false);

    action.execute(info);

    verify(plugin, times(1)).getStorageManager();
  }

  /** 等车头的时候开始了拆挂：走到时这个事件不再算数，拆挂服务自己会重新触发本站牌子。 */
  @Test
  void aCouplingStartedWhileWaitingCancelsTheStation() {
    when(dispatch.whenHeadAtNode(eq(info), any()))
        .thenAnswer(
            call -> {
              deferred.add(call.getArgument(1));
              return true;
            });
    action.execute(info);

    when(dispatch.coupling().operations().inProgress()).thenReturn(true);
    deferred.get(0).run();

    verify(plugin, never()).getStorageManager();
  }
}
