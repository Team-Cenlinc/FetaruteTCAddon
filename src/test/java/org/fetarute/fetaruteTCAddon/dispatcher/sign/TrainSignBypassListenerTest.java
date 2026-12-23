package org.fetarute.fetaruteTCAddon.dispatcher.sign;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import com.bergerkiller.bukkit.tc.properties.CartProperties;
import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import com.bergerkiller.bukkit.tc.rails.RailLookup;
import com.bergerkiller.bukkit.tc.signactions.SignAction;
import com.bergerkiller.bukkit.tc.signactions.SignActionBlocker;
import com.bergerkiller.bukkit.tc.signactions.SignActionDestroy;
import com.bergerkiller.bukkit.tc.signactions.SignActionLauncher;
import com.bergerkiller.bukkit.tc.signactions.SignActionProperties;
import com.bergerkiller.bukkit.tc.signactions.SignActionStation;
import com.bergerkiller.bukkit.tc.signactions.SignActionSwitcher;
import com.bergerkiller.bukkit.tc.signactions.SignActionType;
import com.bergerkiller.bukkit.tc.signactions.SignActionWait;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class TrainSignBypassListenerTest {

  @Test
  void cancelsNonWhitelistedSignsWhenBypassPredicateTrue() {
    TrainSignBypassListener listener = new TrainSignBypassListener(message -> {}, event -> true);

    SignActionEvent event = mock(SignActionEvent.class);
    when(event.isType("destroy")).thenReturn(false);
    when(event.isType("switcher")).thenReturn(false);

    listener.onSignActionEarly(event);

    verify(event).setCancelled(true);
  }

  @Test
  void doesNotCancelDestroySignWhenBypassPredicateTrue() {
    TrainSignBypassListener listener = new TrainSignBypassListener(message -> {}, event -> true);

    SignActionEvent event = mock(SignActionEvent.class);
    when(event.isType("destroy")).thenReturn(true);

    listener.onSignActionEarly(event);

    verify(event, never()).setCancelled(true);
  }

  @Test
  void doesNotCancelSwitcherSignWhenBypassPredicateTrue() {
    TrainSignBypassListener listener = new TrainSignBypassListener(message -> {}, event -> true);

    SignActionEvent event = mock(SignActionEvent.class);
    when(event.isType("destroy")).thenReturn(false);
    when(event.isType("switcher")).thenReturn(true);

    listener.onSignActionEarly(event);

    verify(event, never()).setCancelled(true);
  }

  @Test
  void portalSignPassesOnlyWhenCrossWorldIsEnabled() {
    TrainSignBypassListener listener = new TrainSignBypassListener(message -> {}, event -> true);
    boolean before = GraphSignParsers.portalsEnabled();
    try {
      GraphSignParsers.setPortalsEnabled(true);
      SignActionEvent enabled = mock(SignActionEvent.class);
      when(enabled.getHeader())
          .thenReturn(com.bergerkiller.bukkit.tc.SignActionHeader.parse("[portal]"));
      listener.onSignActionEarly(enabled);
      verify(enabled, never()).setCancelled(true);

      GraphSignParsers.setPortalsEnabled(false);
      SignActionEvent disabled = mock(SignActionEvent.class);
      when(disabled.getHeader())
          .thenReturn(com.bergerkiller.bukkit.tc.SignActionHeader.parse("[portal]"));
      listener.onSignActionEarly(disabled);
      verify(disabled).setCancelled(true);
    } finally {
      GraphSignParsers.setPortalsEnabled(before);
    }
  }

  @Test
  void doesNotCancelWhenBypassPredicateFalse() {
    TrainSignBypassListener listener = new TrainSignBypassListener(message -> {}, event -> false);

    SignActionEvent event = mock(SignActionEvent.class);

    listener.onSignActionEarly(event);

    verify(event, never()).setCancelled(true);
  }

  @Test
  void doesNothingWhenAlreadyCancelled() {
    TrainSignBypassListener listener = new TrainSignBypassListener(message -> {}, event -> true);

    SignActionEvent event = mock(SignActionEvent.class);
    when(event.isCancelled()).thenReturn(true);

    listener.onSignActionEarly(event);

    verify(event, never()).setCancelled(true);
  }

  @Test
  void debugLogOnEarlyWhenDebugPredicateTrue() {
    AtomicInteger debugCount = new AtomicInteger(0);
    TrainSignBypassListener listener =
        new TrainSignBypassListener(
            message -> debugCount.incrementAndGet(),
            ignoredEvent -> true,
            (ignoredEvent, ignoredAction) -> true);

    SignActionEvent event = mock(SignActionEvent.class);
    when(event.isType("destroy")).thenReturn(false);
    when(event.isType("switcher")).thenReturn(false);

    listener.onSignActionEarly(event);
    verify(event).setCancelled(true);

    assertEquals(1, debugCount.get());
  }

  @Test
  void lateHandlerDoesNotDebugLogEvenWhenDebugPredicateTrue() {
    AtomicInteger debugCount = new AtomicInteger(0);
    TrainSignBypassListener listener =
        new TrainSignBypassListener(
            message -> debugCount.incrementAndGet(),
            ignoredEvent -> true,
            (ignoredEvent, ignoredAction) -> true);

    SignActionEvent event = mock(SignActionEvent.class);
    when(event.isType("destroy")).thenReturn(false);
    when(event.isType("switcher")).thenReturn(false);

    listener.onSignActionLate(event);

    verify(event).setCancelled(true);
    verify(event, never()).getAction();
    assertEquals(0, debugCount.get());
  }

  /** 任一节车厢带 FTA_BYPASS 即算；与 TrainCarts 的 matchTag 一样按整串、区分大小写比较，不认前缀相同或大小写不同的标签。 */
  @Test
  void bypassTagIsAnExactTagOnAnyCar() {
    assertTrue(
        TrainSignBypassListener.carriesBypassTag(
            train(Set.of("FTA_OPERATOR_CODE=SURC"), Set.of("FTA_BYPASS", "FTA_LINE_CODE=MT"))));
    assertFalse(
        TrainSignBypassListener.carriesBypassTag(
            train(Set.of("FTA_OPERATOR_CODE=SURC"), Set.of("FTA_LINE_CODE=MT"))));
    assertFalse(TrainSignBypassListener.carriesBypassTag(train(Set.of("fta_bypass"))));
    assertFalse(TrainSignBypassListener.carriesBypassTag(train(Set.of("FTA_BYPASS_OFF"))));
    assertFalse(TrainSignBypassListener.carriesBypassTag(train()));
    assertFalse(TrainSignBypassListener.carriesBypassTag(null));
  }

  /** 不靠牌子文字猜测。覆盖车组进入、车厢模式、离站清动作和红石重新发车。 */
  @Test
  void managedTrainsIgnoreOnlyLocalNativeMotionControls() {
    var listener = forTrain("FTA_ROUTE_ID=route");
    for (var type :
        List.of(
            SignActionType.GROUP_ENTER, SignActionType.GROUP_LEAVE, SignActionType.REDSTONE_ON)) {
      var event = localEvent(mock(SignActionStation.class));
      when(event.getAction()).thenReturn(type);
      listener.onSignActionEarly(event);
      verify(event).setCancelled(true);
    }
    var launch = localEvent(mock(SignActionLauncher.class));
    listener.onSignActionEarly(launch);
    verify(launch).setCancelled(true);
    when(launch.isTrainSign()).thenReturn(false);
    when(launch.isCartSign()).thenReturn(true);
    forTrain("FTA_ROUTE_CODE=R1").onSignActionLate(launch);
    verify(launch, org.mockito.Mockito.times(2)).setCancelled(true);
    for (String speed : List.of("maxspeed", " SpeedLimit ")) {
      var event = localEvent(mock(SignActionProperties.class));
      when(event.getLine(2)).thenReturn(speed);
      forTrain("FTA_ROUTE=R1").onSignActionEarly(event);
      verify(event).setCancelled(true);
    }
  }

  /** 安全、运营和显示动作不参与自动旁路。没有交路的普通车、混合远控和其他属性照常生效。 */
  @Test
  void operationsAndUnmanagedTrainsAreUnaffected() {
    var properties = tagged("FTA_ROUTE_ID=r");
    var listener =
        new TrainSignBypassListener(
            message -> {}, event -> TrainSignBypassListener.shouldBypass(event, properties));
    for (var action :
        List.of(
            SignAction.class,
            SignActionWait.class,
            SignActionBlocker.class,
            SignActionSwitcher.class,
            SignActionDestroy.class)) {
      var event = localEvent(mock(action));
      when(event.getLine(1)).thenReturn("launch");
      listener.onSignActionEarly(event);
      verify(event, never()).setCancelled(true);
      verify(properties, never()).getTags();
    }
    var ordinary = localEvent(mock(SignActionLauncher.class));
    forTrain("FTA_TRAIN_TYPE=EMU").onSignActionEarly(ordinary);
    verify(ordinary, never()).setCancelled(true);
    var property = localEvent(mock(SignActionProperties.class));
    when(property.getLine(2)).thenReturn("destination");
    var remote = localEvent(mock(SignActionLauncher.class));
    when(remote.isTrainSign()).thenReturn(false);
    when(remote.isRCSign()).thenReturn(true);
    var build = localEvent(mock(SignActionLauncher.class));
    when(build.getAction()).thenReturn(SignActionType.NONE);
    for (var event : List.of(property, remote, build)) {
      listener.onSignActionEarly(event);
      verify(event, never()).setCancelled(true);
    }
  }

  private static TrainSignBypassListener forTrain(String tag) {
    var properties = tagged(tag);
    return new TrainSignBypassListener(
        message -> {}, event -> TrainSignBypassListener.shouldBypass(event, properties));
  }

  private static TrainProperties tagged(String tag) {
    var properties = train(Set.of(tag));
    when(properties.hasTags()).thenReturn(true);
    when(properties.getTags()).thenReturn(List.of(tag));
    return properties;
  }

  private static SignActionEvent localEvent(SignAction action) {
    var event = mock(SignActionEvent.class);
    var tracked = mock(RailLookup.TrackedSign.class);
    when(tracked.getAction()).thenReturn(action);
    when(event.getTrackedSign()).thenReturn(tracked);
    when(event.isTrainSign()).thenReturn(true);
    when(event.getAction()).thenReturn(SignActionType.GROUP_ENTER);
    return event;
  }

  @SafeVarargs
  private static TrainProperties train(Set<String>... carts) {
    List<CartProperties> cars = new ArrayList<>();
    for (Set<String> tags : carts) {
      CartProperties cart = mock(CartProperties.class);
      when(cart.getTags()).thenReturn(tags);
      cars.add(cart);
    }
    TrainProperties properties = mock(TrainProperties.class);
    when(properties.iterator()).thenAnswer(invocation -> cars.iterator());
    return properties;
  }
}
