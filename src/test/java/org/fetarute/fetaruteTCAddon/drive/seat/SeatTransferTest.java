package org.fetarute.fetaruteTCAddon.drive.seat;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.bergerkiller.bukkit.common.entity.type.CommonMinecart;
import com.bergerkiller.bukkit.common.wrappers.LongHashSet;
import com.bergerkiller.bukkit.tc.attachments.control.CartAttachmentSeat;
import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import com.bergerkiller.bukkit.tc.controller.MinecartMemberStore;
import com.bergerkiller.bukkit.tc.controller.components.AttachmentControllerMember;
import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("折返换端实际座位与双人恢复")
class SeatTransferTest {
  private final Player driver = mock(Player.class);
  private final Player guard = mock(Player.class);
  private final CartAttachmentSeat front = mock(CartAttachmentSeat.class);
  private final CartAttachmentSeat rear = mock(CartAttachmentSeat.class);

  @Test
  void currentSeatIsIdempotentAndOccupiedSeatIsNeverEvicted() {
    when(front.getEntity()).thenReturn(driver);
    assertTrue(SeatLocator.move(driver, front));
    assertFalse(SeatLocator.move(guard, front));
    verify(front, never()).eject();
    verify(front, never()).enter(any());
  }

  @Test
  void failedExitLeavesBothInPlace() {
    when(front.getEntity()).thenReturn(guard);
    when(rear.getEntity()).thenReturn(driver);
    assertFalse(SeatLocator.transfer(driver, front, guard, rear));
    verify(front).eject();
    verify(front, never()).enter(any());
    verify(rear, never()).enter(any());
  }

  @Test
  void refusedFirstMoveRestoresReleasedGuard() {
    var occupant = new AtomicReference<Entity>(guard);
    when(front.getEntity()).thenAnswer(i -> occupant.get());
    when(rear.getEntity()).thenReturn(driver);
    when(front.eject()).thenAnswer(i -> occupant.compareAndSet(guard, null));
    when(front.canEnter(guard)).thenReturn(true);
    try (var changes = mockStatic(AttachmentControllerMember.class)) {
      changes
          .when(() -> AttachmentControllerMember.handleSeatChange(guard, null, front, false))
          .thenAnswer(i -> occupant.compareAndSet(null, guard));
      assertFalse(SeatLocator.transfer(driver, front, guard, rear));
      assertSame(guard, occupant.get());
      verify(rear, never()).enter(any());
    }
  }

  /** 两端相距百格。已在车尾的值乘人员可换到车头，接班和远处玩家不能借此跨距离上车。 */
  @Test
  void longTrainChecksTheBoundCarAndPreservesPickupRange() {
    MinecartGroup group;
    try (var ignored = mockConstruction(LongHashSet.class)) {
      group = mock(MinecartGroup.class);
    }
    var world = mock(World.class);
    when(group.getWorld()).thenReturn(world);
    when(group.size()).thenReturn(2);
    var properties = mock(TrainProperties.class);
    when(group.getProperties()).thenReturn(properties);
    when(properties.getTrainName()).thenReturn("test");
    var head = car(world, 0, front);
    var tail = car(world, 100, rear);
    when(group.head()).thenAnswer(i -> head);
    when(group.get(0)).thenAnswer(i -> head);
    when(group.get(1)).thenAnswer(i -> tail);
    when(driver.getWorld()).thenReturn(world);
    when(driver.getLocation()).thenReturn(new Location(world, 100, 64, 0));
    when(driver.getEyeLocation()).thenReturn(new Location(world, 100, 65, 0));
    when(front.canEnter(driver)).thenReturn(true);
    when(front.enter(driver))
        .thenAnswer(
            i -> {
              when(front.getEntity()).thenReturn(driver);
              return true;
            });
    var cabs = CabSeats.of(List.of(List.of(0), List.of(0)));
    assertTrue(SeatLocator.canReseat(driver, group, new SeatBinding("test", 1, 0)));
    assertFalse(SeatLocator.canReseat(driver, group, new SeatBinding("test", 0, 0)));
    assertTrue(SeatLocator.enterCab(driver, group, cabs, CabSeats.End.HEAD).isEmpty());
    assertEquals(
        new SeatBinding("test", 0, 0),
        SeatLocator.changeCab(driver, group, cabs, CabSeats.End.HEAD).orElseThrow());
    when(driver.getLocation()).thenReturn(new Location(world, 200, 64, 0));
    assertTrue(SeatLocator.changeCab(driver, group, cabs, CabSeats.End.HEAD).isEmpty());
  }

  private static MinecartMember<?> car(World world, double x, CartAttachmentSeat seat) {
    MinecartMember<?> member = mock(MinecartMember.class);
    var cart = mock(CommonMinecart.class);
    doReturn(cart).when(member).getEntity();
    when(cart.getLocation()).thenReturn(new Location(world, x, 64, 0));
    var controller = mock(AttachmentControllerMember.class);
    when(member.getAttachments()).thenReturn(controller);
    when(controller.getAllAttachments()).thenReturn(List.of(seat));
    return member;
  }

  /** 两节车厢各有一个驾驶座。模拟 TrainCarts 在同一个调用内变更原座、目标座和乘客信息。 */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void changesViaSourceMemberAndRollsBackWhenSecondEntryFails(boolean allowGuard) {
    var first = new AtomicReference<Entity>(guard);
    var last = new AtomicReference<Entity>(driver);
    when(front.getEntity()).thenAnswer(i -> first.get());
    when(rear.getEntity()).thenAnswer(i -> last.get());
    when(front.canEnter(any())).thenAnswer(i -> first.get() == null);
    when(rear.canEnter(any())).thenAnswer(i -> last.get() == null);
    when(front.eject()).thenAnswer(i -> first.compareAndSet(guard, null));
    Entity car = mock(Entity.class);
    when(driver.getVehicle()).thenReturn(car);
    MinecartMember<?> member = mock(MinecartMember.class);
    var controller = mock(AttachmentControllerMember.class);
    when(member.getAttachments()).thenReturn(controller);
    when(controller.findSeatOfExistingPassenger(driver))
        .thenAnswer(i -> last.get() == driver ? rear : front);
    try (var store = mockStatic(MinecartMemberStore.class);
        var changes = mockStatic(AttachmentControllerMember.class)) {
      store.when(() -> MinecartMemberStore.getFromEntity(car)).thenReturn(member);
      changes
          .when(() -> AttachmentControllerMember.handleSeatChange(guard, null, rear, false))
          .thenAnswer(i -> allowGuard && last.compareAndSet(null, guard));
      changes
          .when(() -> AttachmentControllerMember.handleSeatChange(guard, null, front, false))
          .thenAnswer(i -> first.compareAndSet(null, guard));
      changes
          .when(() -> AttachmentControllerMember.handleSeatChange(driver, rear, front, false))
          .thenAnswer(i -> last.compareAndSet(driver, null) && first.compareAndSet(null, driver));
      changes
          .when(() -> AttachmentControllerMember.handleSeatChange(driver, front, rear, false))
          .thenAnswer(i -> first.compareAndSet(driver, null) && last.compareAndSet(null, driver));
      assertEquals(allowGuard, SeatLocator.transfer(driver, front, guard, rear));
      assertSame(allowGuard ? driver : guard, first.get());
      assertSame(allowGuard ? guard : driver, last.get());
    }
  }
}
