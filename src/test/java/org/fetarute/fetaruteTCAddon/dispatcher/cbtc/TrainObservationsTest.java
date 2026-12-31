package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.bergerkiller.bukkit.common.entity.type.CommonMinecart;
import com.bergerkiller.bukkit.tc.attachments.config.AttachmentModel;
import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.controller.components.RailState;
import com.bergerkiller.bukkit.tc.controller.components.RailTracker;
import com.bergerkiller.bukkit.tc.controller.components.RailTrackerMember;
import com.bergerkiller.bukkit.tc.properties.CartProperties;
import com.bergerkiller.bukkit.tc.properties.CartPropertiesStore;
import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import com.bergerkiller.bukkit.tc.rails.WorldRailLookup;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry.RouteProgressEntry;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.DirectedTraversalContext.DirectedEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ExpandedPathPlan;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.MovementPlanSnapshot;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.junit.jupiter.api.Test;

/** 旁路只消费已发布的计划和选区成员；用可控时钟检查预算与跨班次边界。 */
class TrainObservationsTest {
  private final NodeId a = NodeId.of("A"), b = NodeId.of("B"), c = NodeId.of("C");
  private final EdgeId ab = EdgeId.undirected(a, b), bc = EdgeId.undirected(b, c);
  private final RailBlockPos origin = new RailBlockPos(0, 64, 0);
  private final UUID route = UUID.randomUUID();
  private final RouteId code = RouteId.of("MT");
  private final TrainObservations.Budget budget = new TrainObservations.Budget(0, () -> 0);

  private SectionIndex index(int count) {
    var result = new SectionIndex(false);
    var path = RailPath.create(new Vector(), new Vector(1, 0, 0));
    for (int i = 0; i < count; i++) {
      result.add(origin.offset(i, 0, 0), path, true, 0, 1, Set.of(i == 0 ? ab : bc));
    }
    return result;
  }

  /** 沿用自动闭塞测试的区块容器替身，避免 TC 静态初始化访问未启动的服务器。 */
  private MinecartGroup existingGroup() {
    try (var chunks = mockConstruction(com.bergerkiller.bukkit.common.wrappers.LongHashSet.class)) {
      return mock(MinecartGroup.class);
    }
  }

  private MinecartMember<?> member(MinecartGroup group, World world, UUID id) {
    MinecartMember<?> member = mock(MinecartMember.class);
    var entity = mock(CommonMinecart.class);
    doReturn(entity).when(member).getEntity();
    when(entity.getUniqueId()).thenReturn(id);
    when(entity.getWorld()).thenReturn(world);
    when(member.hasInitializedGroup()).thenReturn(true);
    when(member.getGroup()).thenReturn(group);
    when(group.getWorld()).thenReturn(world);
    when(group.size()).thenReturn(1);
    when(group.get(0)).thenAnswer(i -> member);
    when(group.head()).thenAnswer(i -> member);
    return member;
  }

  @Test
  void onlyCoalescesEndBoxesWithAnExactRectangularUnion() {
    for (int offset : List.of(0, 1)) {
      var section = index(20);
      section.endpoint(new Vector(0, 64, 0));
      section.endpoint(new Vector(20, 64, offset));
      var world = mock(World.class);
      when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
      section.checkEnds(world, Set.of(), budget);
      assertEquals(1 + offset, section.endStats().calls());
      assertEquals(0, section.endStats().rejected());
      verify(world, times(1 + offset))
          .getNearbyEntities(any(org.bukkit.util.BoundingBox.class), any());
    }
  }

  @Test
  void coldStartDetectsBodyOutsideTheLastRailWithoutLoadingChunks() {
    var section = index(100);
    section.cover(new RailFootprintCell(99, 64, 0));
    section.endpoint(new Vector(0, 64, 0));
    section.endpoint(new Vector(100, 64, 0));
    World world = mock(World.class);
    assertThrows(IllegalArgumentException.class, () -> section.checkEnds(world, Set.of(), budget));
    verify(world, never()).getNearbyEntities(any(org.bukkit.util.BoundingBox.class), any());
    when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
    var minecart = mock(org.bukkit.entity.Minecart.class);
    var id = UUID.randomUUID();
    when(minecart.getUniqueId()).thenReturn(id);
    when(minecart.getWorld()).thenReturn(world);
    when(minecart.getLocation()).thenReturn(new Location(world, 103, 64, 0));
    when(world.getNearbyEntities(any(org.bukkit.util.BoundingBox.class), any()))
        .thenReturn(List.of(minecart));
    var cart = mock(CartProperties.class);
    var model = mock(AttachmentModel.class);
    when(cart.getModel()).thenReturn(model);
    when(model.getCartLength()).thenReturn(10f);
    try (var store = mockStatic(CartPropertiesStore.class)) {
      when(CartPropertiesStore.getByUUID(id)).thenReturn(cart);
      assertEquals(
          "handover endpoint",
          assertThrows(
                  IllegalArgumentException.class, () -> section.checkEnds(world, Set.of(), budget))
              .getMessage());
      assertEquals(2, section.endStats().rejected());
      assertEquals(1, section.endStats().carts());
      section.checkEnds(world, Set.of(id), budget);
      when(minecart.getLocation()).thenReturn(new Location(world, 108, 64, 0));
      section.checkEnds(world, Set.of(), budget);
      assertThrows(IllegalArgumentException.class, () -> SectionIndex.padding(29));
    }
  }

  @Test
  void lastWheelLeavingDoesNotClearThePaddedBody() {
    var section = index(100);
    section.cover(new RailFootprintCell(99, 64, 0));
    World world = mock(World.class);
    when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
    var group = existingGroup();
    var id = UUID.randomUUID();
    var member = member(group, world, id);
    var consist = new ObservedConsist(group, world, budget);
    assertSame(group, consist.handle().physicalRuntimeIdentity());
    assertSame(consist.handle(), consist.handle());
    var state = new RailState();
    var piece = mock(RailPiece.class);
    var block = mock(Block.class);
    when(block.getWorld()).thenReturn(world);
    when(piece.block()).thenReturn(block);
    when(piece.world()).thenReturn(world);
    state.setRailPiece(piece);
    state.position().setLocation(new Location(world, 103, 64, 0));
    var tracker = mock(RailTrackerMember.class);
    var tracked = new RailTracker.TrackedRail(member, state, false);
    when(member.getRailTracker()).thenReturn(tracker);
    when(tracker.getRail()).thenReturn(tracked);
    var cart = mock(CartProperties.class);
    var model = mock(AttachmentModel.class);
    var properties = mock(TrainProperties.class);
    when(cart.getTrainProperties()).thenReturn(properties);
    when(cart.getModel()).thenReturn(model);
    when(model.getCartLength()).thenReturn(10f);
    try (var store = mockStatic(CartPropertiesStore.class)) {
      when(CartPropertiesStore.getByUUID(id)).thenReturn(cart);
      assertTrue(consist.check(group, world, section, false, budget));
      for (int i = 0; i < 5; i++) {
        assertFalse(consist.check(group, world, section, true, budget));
      }
      state.position().setLocation(new Location(world, 106, 64, 0));
      assertFalse(consist.check(group, world, section, true, budget));
      state.position().setLocation(new Location(world, 106.1, 64, 0));
      assertTrue(consist.check(group, world, section, true, budget));
      when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(false);
      assertFalse(consist.check(group, world, section, true, budget));
      when(group.isUnloaded()).thenReturn(true);
      assertThrows(
          IllegalStateException.class, () -> consist.check(group, world, section, true, budget));
      verify(member, never()).getProperties();
    }
  }

  private final UUID table = UUID.randomUUID(), duty = UUID.randomUUID();

  private String dutyToken(int day, int progress) {
    return "1,"
        + table
        + ",123,"
        + duty
        + ",2026-10-0"
        + day
        + ","
        + progress
        + ","
        + UUID.randomUUID();
  }

  @Test
  void sameNameAndRouteRequireNewLocalPlanAfterEachServiceChange() {
    var group = existingGroup();
    var world = mock(World.class);
    var member = member(group, world, UUID.randomUUID());
    var consist = new ObservedConsist(group, world, budget);
    var entry =
        new RouteProgressEntry(
            "T", route, code, 1, Optional.of(c), Optional.of(a), SignalAspect.STOP, Instant.EPOCH);
    var props = mock(TrainProperties.class);
    when(props.hasTags()).thenReturn(true);
    when(props.getTrainName()).thenReturn("T");
    var config = mock(ConfigManager.ConfigView.class);
    when(config.trainConfigSettings())
        .thenReturn(new ConfigManager.TrainConfigSettings("EMU", Map.of()));
    var tags = new java.util.HashSet<>(Set.of("FTA_ROUTE_ID=" + route, "FTA_RUN_ID=run1"));
    when(props.getTags()).thenReturn(tags);
    Instant now = Instant.EPOCH;
    String secondDay = "FTA_TIMETABLE_DUTY=" + dutyToken(2, 1);
    for (String tag :
        List.of(
            "FTA_TRAIN_UID=server-a-1",
            "FTA_TICKET_ID=T1",
            "FTA_TIMETABLE_DUTY=" + dutyToken(1, 1),
            secondDay,
            "FTA_TRAIN_UID=server-b-1",
            "FTA_RUN_ID=run2")) {
      tags.removeIf(s -> s.startsWith(tag.substring(0, tag.indexOf('=') + 1)));
      tags.add(tag);
      var binding = consist.bind(props, entry, config, now);
      assertTrue(binding.earliest(Instant.EPOCH).isAfter(now));
      now = now.plusMillis(100);
      assertSame(binding, consist.bind(props, entry, config, now));
      assertEquals(now, binding.earliest(now));
    }
    var movement = movement(List.of(a, b, c));
    var cart = mock(CartProperties.class);
    when(cart.getTrainProperties()).thenReturn(props);
    when(props.getHolder()).thenReturn(group);
    var model = mock(AttachmentModel.class);
    when(cart.getModel()).thenReturn(model);
    when(model.getCartLength()).thenReturn(2f);
    assertEquals(2.0, consist.recordPadding(0, cart));
    consist.sampled(entry, movement, now, 5000);
    try (var store = mockStatic(CartPropertiesStore.class)) {
      when(CartPropertiesStore.getByUUID(consist.cars().getFirst())).thenReturn(cart);
      TrainObservations.Plans same = (name, min, at) -> Optional.of(movement);
      assertTrue(consist.current(group, world, same, name -> Optional.of(entry), now, budget));
      assertFalse(
          consist.current(
              group,
              world,
              (name, min, at) -> Optional.empty(),
              name -> Optional.of(entry),
              now,
              budget));
      when(model.getCartLength()).thenReturn(26f);
      assertFalse(consist.current(group, world, same, name -> Optional.of(entry), now, budget));
      assertEquals(14, consist.recordPadding(0, cart));
      assertTrue(consist.consumeGeometryChange());
      assertFalse(consist.consumeGeometryChange());
      consist.sampled(entry, movement, now, 5000);
      assertTrue(consist.current(group, world, same, name -> Optional.of(entry), now, budget));
      tags.remove(secondDay);
      assertFalse(consist.current(group, world, same, name -> Optional.of(entry), now, budget));
    }
    tags.remove("FTA_ROUTE_ID=" + route);
    assertThrows(
        IllegalArgumentException.class, () -> consist.bind(props, entry, config, Instant.MAX));
    com.bergerkiller.bukkit.common.entity.CommonEntity<?> entity = member.getEntity();
    when(entity.getWorld()).thenReturn(mock(World.class));
    assertThrows(
        IllegalStateException.class, () -> consist.check(group, world, index(2), false, budget));
    verify(props, never()).setTags(any(String[].class));
  }

  /** 同步动力整对生效，换班撤销或仅残留一个标签时回退永久参数。 */
  @Test
  void extraMotionFollowsTheCurrentConsistTags() {
    var group = existingGroup();
    var world = mock(World.class);
    member(group, world, UUID.randomUUID());
    var consist = new ObservedConsist(group, world, budget);
    var entry =
        new RouteProgressEntry(
            "T", route, code, 1, Optional.of(c), Optional.of(a), SignalAspect.STOP, Instant.EPOCH);
    var props = mock(TrainProperties.class);
    when(props.getTrainName()).thenReturn("T");
    var config = mock(ConfigManager.ConfigView.class);
    when(config.trainConfigSettings())
        .thenReturn(new ConfigManager.TrainConfigSettings("EMU", Map.of()));
    var tags =
        new java.util.HashSet<>(
            Set.of(
                "FTA_ROUTE_ID=" + route,
                "FTA_TRAIN_UID=u",
                "FTA_TICKET_ID=t",
                "FTA_TRAIN_ACCEL_BPS2=0.5",
                "FTA_TRAIN_DECEL_BPS2=0.7",
                "FTA_TRAIN_MAX_BPS=18",
                "FTA_EXTRA_ACCEL_BPS2=1.2",
                "FTA_EXTRA_DECEL_BPS2=1.4"));
    when(props.getTags()).thenReturn(tags);
    consist.bind(props, entry, config, Instant.EPOCH);
    assertEquals(1.2, consist.motion().accelBps2());
    assertEquals(1.4, consist.motion().decelBps2());
    assertEquals(18.0, consist.motion().capped(24));
    tags.remove("FTA_EXTRA_DECEL_BPS2=1.4");
    consist.bind(props, entry, config, Instant.EPOCH.plusMillis(50));
    assertEquals(0.5, consist.motion().accelBps2());
    assertEquals(0.7, consist.motion().decelBps2());
  }

  /** 计划必须在读取结果时仍新鲜，车次、身份和制动证据都必须唯一且未变化。 */
  @Test
  void validatesLiveEvidenceAndReadsTagsOncePerCheck() {
    var group = existingGroup();
    var world = mock(World.class);
    member(group, world, UUID.randomUUID());
    var consist = new ObservedConsist(group, world, budget);
    var entry =
        new RouteProgressEntry(
            "T", route, code, 1, Optional.of(c), Optional.of(a), SignalAspect.STOP, Instant.EPOCH);
    var props = mock(TrainProperties.class);
    when(props.hasTags()).thenReturn(true);
    when(props.getTrainName()).thenReturn("T");
    when(props.getHolder()).thenReturn(group);
    var config = mock(ConfigManager.ConfigView.class);
    when(config.trainConfigSettings())
        .thenReturn(new ConfigManager.TrainConfigSettings("EMU", Map.of()));
    var tags =
        new java.util.HashSet<>(
            Set.of(
                "FTA_ROUTE_ID=" + route,
                "FTA_TRAIN_UID=u",
                "FTA_TICKET_ID=t",
                "FTA_TRAIN_DECEL_BPS2=4"));
    when(props.getTags()).thenReturn(tags);
    var binding = consist.bind(props, entry, config, Instant.EPOCH);
    verify(props).getTags();
    var motion = consist.motion();
    tags.add("FTA_ROUTE_UPDATED_AT=1000");
    var now = Instant.EPOCH.plusSeconds(10);
    assertSame(binding, consist.bind(props, entry, config, now));
    assertSame(motion, consist.motion());
    verify(props, times(2)).getTags();
    var movement = movement(List.of(a, b, c));
    var cart = mock(CartProperties.class);
    when(cart.getTrainProperties()).thenReturn(props);
    var model = mock(AttachmentModel.class);
    when(cart.getModel()).thenReturn(model);
    when(model.getCartLength()).thenReturn(2f);
    assertEquals(2.0, consist.recordPadding(0, cart));
    consist.sampled(entry, movement, now, 5000);
    try (var store = mockStatic(CartPropertiesStore.class)) {
      when(CartPropertiesStore.getByUUID(consist.cars().getFirst())).thenReturn(cart);
      TrainObservations.Plans plans =
          (name, min, at) ->
              Optional.of(movement).filter(m -> !now.minusMillis(4990).isBefore(min));
      assertTrue(consist.current(group, world, plans, name -> Optional.of(entry), now, budget));
      assertFalse(
          consist.current(
              group, world, plans, name -> Optional.of(entry), now.plusMillis(200), budget));
      tags.remove("FTA_TRAIN_DECEL_BPS2=4");
      tags.add("FTA_TRAIN_DECEL_BPS2=1");
      assertFalse(consist.current(group, world, plans, name -> Optional.of(entry), now, budget));
      for (var duplicate :
          List.of(
              "fta_ticket_id=T2",
              "FTA_TRAIN_UID=another",
              "FTA_TRAIN_DECEL_BPS2=2",
              "FTA_RUN_ID=",
              "FTA_TIMETABLE_DUTY=broken",
              "FTA_MATERIALIZED_ROLLBACK_PENDING=1")) {
        consist.bind(props, entry, config, now);
        assertEquals(1.0, consist.motion().decelBps2());
        consist.sampled(entry, movement, now, 5000);
        tags.add(duplicate);
        assertFalse(
            consist.current(
                group,
                world,
                (name, min, at) -> Optional.of(movement),
                name -> Optional.of(entry),
                now,
                budget));
        assertThrows(
            IllegalArgumentException.class,
            () -> consist.bind(props, entry, config, now),
            duplicate);
        tags.remove(duplicate);
        assertTrue(consist.bind(props, entry, config, now).since().isAfter(now));
      }
    }
  }

  private ObservedConsist.Binding binding(String uid, String run, String ticket, String token) {
    return ObservedConsist.Binding.bind(
        Optional.empty(),
        uid,
        route,
        new ShadowFrame.Service(
            Optional.of(ticket), Optional.of(token), Optional.of(uid), Optional.of(run)),
        Instant.EPOCH);
  }

  @Test
  void rejectsDuplicateTicketRunAndDutyRegardlessOfTrainNameOrTripProgress() {
    var ids = new TrainObservations.Identities();
    ids.add(binding("a", "a", "first", dutyToken(1, 1)));
    assertThrows(
        IllegalArgumentException.class, () -> ids.add(binding("b", "b", "first", dutyToken(2, 1))));
    assertThrows(
        IllegalArgumentException.class, () -> ids.add(binding("c", "a", "third", dutyToken(2, 1))));
    assertThrows(
        IllegalArgumentException.class,
        () -> ids.add(binding("d", "d", "fourth", dutyToken(1, 2))));
    ids.add(binding("e", "e", "fifth", dutyToken(2, 1)));

    ids.clear();
    ids.add(binding("a", "a", "first", dutyToken(1, 1)));
    assertThrows(
        IllegalArgumentException.class, () -> ids.add(binding("b", "b", "first", dutyToken(2, 1))));
  }

  @Test
  void detachedMemberDoesNotCreateProperties() {
    MinecartMember<?> member = mock(MinecartMember.class);
    assertThrows(IllegalArgumentException.class, () -> TrainObservations.existingCart(member));
    verify(member, never()).getProperties();
    verify(member, never()).getGroup();
  }

  @Test
  void onlyLooksUpSectionOriginsAndNeverCreatesAGroup() {
    var lookup = mock(WorldRailLookup.class);
    var section = index(2);
    MinecartMember<?> member = mock(MinecartMember.class);
    var group = existingGroup();
    when(member.hasInitializedGroup()).thenReturn(true);
    when(member.getGroup()).thenReturn(group);
    when(lookup.findMembersOnRail(section.at(0).origin())).thenReturn(List.of(member));
    when(lookup.findMembersOnRail(section.at(1).origin())).thenReturn(List.of(member));
    var found = TrainObservations.candidates(lookup, section, budget);
    assertEquals(1, found.size());
    assertTrue(found.contains(group));
    verify(lookup).findMembersOnRail(section.at(0).origin());
    verify(lookup).findMembersOnRail(section.at(1).origin());
    verify(lookup).getBlockIndex();
    verifyNoMoreInteractions(lookup);
    verifyNoInteractions(group);
    assertTrue(TrainObservations.sameGroups(lookup, section, found, budget));
    var incoming = existingGroup();
    MinecartMember<?> other = mock(MinecartMember.class);
    when(other.hasInitializedGroup()).thenReturn(true);
    when(other.getGroup()).thenReturn(incoming);
    when(lookup.findMembersOnRail(section.at(1).origin())).thenReturn(List.of(other));
    assertFalse(TrainObservations.sameGroups(lookup, section, found, budget));
    when(lookup.findMembersOnRail(section.at(0).origin())).thenReturn(List.of(other));
    assertFalse(TrainObservations.sameGroups(lookup, section, found, budget));
    verifyNoInteractions(incoming);
    MinecartMember<?> detached = mock(MinecartMember.class);
    when(lookup.findMembersOnRail(section.at(0).origin())).thenReturn(List.of(detached));
    assertThrows(
        IllegalArgumentException.class,
        () -> TrainObservations.candidates(lookup, section, budget));
    verify(detached, never()).getGroup();
  }

  /** 缓存远小于长边时仍能发现末端新来的车，不遍历数千个空位置。 */
  @Test
  void longSectionChecksAllCachedOriginsIncludingNewArrivals() {
    var lookup = mock(WorldRailLookup.class);
    var section = index(640);
    var first = section.at(0).origin();
    var end = section.at(639).origin();
    var outside = new com.bergerkiller.bukkit.common.bases.IntVector3(-10000, 63, 5000);
    when(lookup.getBlockIndex()).thenReturn(List.of(first, outside), List.of(first, outside, end));
    assertTrue(TrainObservations.candidates(lookup, section, budget).isEmpty());
    MinecartMember<?> member = mock(MinecartMember.class);
    when(member.hasInitializedGroup()).thenReturn(true);
    var group = existingGroup();
    when(member.getGroup()).thenReturn(group);
    when(lookup.findMembersOnRail(end)).thenReturn(List.of(member));
    assertTrue(TrainObservations.candidates(lookup, section, budget).contains(group));
    verify(lookup, never()).findMembersOnRail(outside);
    verify(lookup, never()).findMembersOnRail(section.at(200).origin());
  }

  /** 等量替换轨块和在原轨块换车都不得复用上一拍的成员。 */
  @Test
  void sparseIndexRechecksBothKeysAndOccupants() {
    var lookup = mock(WorldRailLookup.class);
    var section = index(640);
    var first = section.at(0).origin();
    var end = section.at(639).origin();
    var keys = new java.util.HashSet<>(Set.of(first));
    when(lookup.getBlockIndex()).thenReturn(keys);
    assertTrue(TrainObservations.candidates(lookup, section, budget).isEmpty());
    var group = existingGroup();
    MinecartMember<?> member = mock(MinecartMember.class);
    when(member.hasInitializedGroup()).thenReturn(true);
    when(member.getGroup()).thenReturn(group);
    when(lookup.findMembersOnRail(first)).thenReturn(List.of(member));
    assertTrue(TrainObservations.candidates(lookup, section, budget).contains(group));
    keys.remove(first);
    keys.add(end);
    assertTrue(TrainObservations.candidates(lookup, section, budget).isEmpty());
    verify(lookup, times(2)).findMembersOnRail(first);
    verify(lookup).findMembersOnRail(end);
  }

  @Test
  void budgetStopsInsideBusyRailAndLongEmptySection() {
    var lookup = mock(WorldRailLookup.class);
    var section = index(640);
    var clock = new AtomicLong();
    var limited = new TrainObservations.Budget(0, () -> clock.getAndAdd(1_000_000));
    assertThrows(
        IllegalArgumentException.class,
        () -> TrainObservations.candidates(lookup, section, limited));
    verify(lookup, never()).findMembersOnRail(section.at(32).origin());
    MinecartMember<?> member = mock(MinecartMember.class);
    when(member.hasInitializedGroup()).thenReturn(true);
    var group = existingGroup();
    when(member.getGroup()).thenReturn(group);
    when(lookup.findMembersOnRail(section.at(0).origin()))
        .thenReturn(java.util.Collections.nCopies(100, member));
    clock.set(0);
    assertEquals(
        "budget",
        assertThrows(
                IllegalArgumentException.class,
                () -> TrainObservations.candidates(lookup, section, limited))
            .getMessage());
    verify(member).getGroup();
  }

  private RailNode node(NodeId id) {
    var node = mock(RailNode.class);
    when(node.id()).thenReturn(id);
    return node;
  }

  private MovementPlanSnapshot movement(List<NodeId> nodes) {
    List<DirectedEdge> edges = new ArrayList<>();
    for (int i = 1; i < nodes.size(); i++) {
      var from = nodes.get(i - 1);
      var to = nodes.get(i);
      edges.add(new DirectedEdge(EdgeId.undirected(from, to), from, to));
    }
    return new MovementPlanSnapshot(
        "T",
        Optional.of(code),
        1,
        Optional.of(a),
        Optional.of(a),
        Optional.of(a),
        Optional.of(b),
        new ExpandedPathPlan(nodes, edges, Map.of(), Map.of()),
        List.of(),
        1,
        1,
        "sample");
  }

  @Test
  void onlyActualDirectedPathToExitCountsIncludingDynamicChoice() {
    var plan =
        new SectionPlan(List.of(node(a), node(b), node(c)), List.of(ab, bc), Map.of(), Set.of(), 2);
    var entry =
        new RouteProgressEntry(
            "T", route, code, 1, Optional.of(c), Optional.of(a), SignalAspect.STOP, Instant.EPOCH);
    var section = index(2);
    var world = mock(World.class);
    var group = existingGroup();
    member(group, world, UUID.randomUUID());
    var consist = new ObservedConsist(group, world, budget);
    var reader =
        new TrainObservations(
            world, section, plan, name -> Optional.of(entry), (name, min, now) -> Optional.empty());
    assertTrue(
        reader.matches(movement(List.of(a, b, c)), entry, section.at(0), 1.0, consist, budget));
    assertFalse(
        reader.matches(movement(List.of(a, b)), entry, section.at(0), 1.0, consist, budget));
    assertFalse(
        reader.matches(
            movement(List.of(a, b, NodeId.of("D"))), entry, section.at(0), 1.0, consist, budget));
    assertFalse(
        reader.matches(movement(List.of(b, a, c)), entry, section.at(0), 1.0, consist, budget));
    assertFalse(
        reader.matches(movement(List.of(a, b, c)), entry, section.at(1), 2.0, consist, budget));
  }

  /** 009 的触发早于首车中心换边，首车包络、进度和完整的剩余计划缺一不可。 */
  @Test
  void signMayAdvanceAtTheFrontOfTheFirstCarOnly() {
    var plan =
        new SectionPlan(List.of(node(a), node(b), node(c)), List.of(ab, bc), Map.of(), Set.of(), 2);
    var atB =
        new RouteProgressEntry(
            "T",
            route,
            code,
            1,
            Optional.of(c),
            Optional.of(b),
            SignalAspect.PROCEED,
            Instant.EPOCH);
    var atA =
        new RouteProgressEntry(
            "T",
            route,
            code,
            1,
            Optional.of(c),
            Optional.of(a),
            SignalAspect.PROCEED,
            Instant.EPOCH);
    var section = index(2);
    var world = mock(World.class);
    var group = existingGroup();
    member(group, world, UUID.randomUUID());
    var consist = new ObservedConsist(group, world, budget);
    var reader =
        new TrainObservations(
            world,
            section,
            plan,
            name -> Optional.of(atB),
            (name, min, now) -> Optional.empty(),
            Optional.empty(),
            Map.of(ab, 1.0, bc, 2.0));
    var next = movement(List.of(b, c));
    assertTrue(reader.matches(next, atB, section.at(0), 1.0, consist, budget));
    consist.sampled(atB, next, Instant.EPOCH, 5000);
    assertTrue(consist.verifiedPath(next));
    assertFalse(consist.verifiedPath(movement(List.of(b, c))));
    assertTrue(reader.matches(next, atB, section.at(0), 1.0, consist, budget));
    var expired = new TrainObservations.Budget(0, () -> TrainObservations.Budget.LIMIT_NANOS);
    assertThrows(
        TrainObservations.BudgetExceeded.class,
        () -> reader.matches(next, atB, section.at(0), 1.0, consist, expired));
    assertFalse(reader.matches(next, atB, section.at(0), 0.99, consist, budget));
    assertFalse(reader.matches(next, atA, section.at(0), 1.1, consist, budget));
    assertFalse(reader.matches(next, atB, section.at(0), Double.NaN, consist, budget));
    assertTrue(
        section
            .piece(
                new com.bergerkiller.bukkit.common.bases.IntVector3(
                    origin.x() - 1, origin.y(), origin.z()))
            .isEmpty());
    assertFalse(reader.matches(movement(List.of(c, b)), atB, section.at(0), 1.1, consist, budget));
    assertFalse(
        reader.matches(
            movement(List.of(b, NodeId.of("D"))), atB, section.at(0), 1.1, consist, budget));
  }

  private ShadowFrame.Train train(int id, double head, int middle, String ticket, String duty) {
    return new ShadowFrame.Train(
        "T" + id,
        List.of(new UUID(id, 1), new UUID(id, middle), new UUID(id, 3)),
        new ShadowFrame.Service(
            Optional.of(ticket), Optional.of(duty), Optional.empty(), Optional.empty()),
        code.value(),
        route,
        1,
        head,
        head - 3,
        32,
        2,
        4,
        SignalAspect.PROCEED);
  }

  @Test
  void passingThroughAnotherTrainIsRejectedEvenWhenEachStepLooksPlausible() {
    var rear = train(1, 100, 2, "1", "D");
    var front = train(2, 103.1, 2, "2", "D");
    var nextRear = train(1, 106.4, 2, "1", "D");
    var nextFront = train(2, 103.2, 2, "2", "D");
    assertTrue(TrainObservations.continuous(rear, nextRear, 200_000_000));
    assertTrue(TrainObservations.continuous(front, nextFront, 200_000_000));
    assertFalse(
        TrainObservations.appendContinuous(
            List.of(rear, front),
            Map.of(rear.headId(), nextRear, front.headId(), nextFront),
            200_000_000,
            new ArrayList<>()));
  }

  @Test
  void sameRouteHandoffAndMiddleCarSwapRequireAnotherBaseline() {
    var prior = train(1, 100, 2, "A", "day-1");
    assertFalse(TrainObservations.continuous(prior, train(1, 101, 2, "B", "day-1"), 200_000_000));
    assertFalse(TrainObservations.continuous(prior, train(1, 101, 2, "A", "day-2"), 200_000_000));
    assertFalse(TrainObservations.continuous(prior, train(1, 101, 4, "A", "day-1"), 200_000_000));
    assertFalse(TrainObservations.continuous(prior, train(1, 110, 2, "A", "day-1"), 200_000_000));
    assertFalse(TrainObservations.continuous(prior, prior, ShadowFrame.MAX_AGE_NANOS));
  }
}
