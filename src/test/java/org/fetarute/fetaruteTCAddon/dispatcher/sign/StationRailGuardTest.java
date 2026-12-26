package org.fetarute.fetaruteTCAddon.dispatcher.sign;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry.RouteProgressEntry;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.junit.jupiter.api.Test;

class StationRailGuardTest {
  @Test
  void returnStopUsesThePhysicalNoseAndRejectsOvershoot() {
    assertTrue(StationRailGuard.atReturnMark(5.4, 5));
    assertTrue(StationRailGuard.atReturnMark(2.5, 2.5));
    assertFalse(StationRailGuard.atReturnMark(4.99, 5));
    assertFalse(StationRailGuard.atReturnMark(8, 5));
    assertFalse(StationRailGuard.atReturnMark(1, 0));
    assertFalse(StationRailGuard.atReturnMark(Double.NaN, 5));
  }

  /** 不能把邻股道、旧世界或已拆除站牌当成新进站。 */
  @Test
  void stationColumnIsExact() {
    World world = mock(World.class);
    UUID uid = UUID.randomUUID();
    when(world.getUID()).thenReturn(uid);
    Block rail = mock(Block.class);
    when(rail.getWorld()).thenReturn(world);
    when(rail.getX()).thenReturn(3001);
    when(rail.getY()).thenReturn(69);
    when(rail.getZ()).thenReturn(2669);
    var registry = new SignNodeRegistry();
    var station =
        new SignNodeDefinition(
            NodeId.of("SURC:S:NTA:2"), NodeType.STATION, Optional.empty(), Optional.empty());
    registry.put(uid, "Towny", 3001, 67, 2669, station);
    assertEquals(station, registry.guardSignNear(rail).orElseThrow().definition());
    String key = uid + ":3001:67:2669";
    assertEquals(station, registry.snapshot().get(key));
    assertEquals(station, registry.snapshotInfos().get(key).definition());
    when(rail.getX()).thenReturn(3002);
    assertTrue(registry.guardSignNear(rail).isEmpty());
    when(rail.getX()).thenReturn(3001);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    assertTrue(registry.guardSignNear(rail).isEmpty());
    registry.clear();
    when(world.getUID()).thenReturn(uid);
    assertTrue(registry.guardSignNear(rail).isEmpty());
  }

  /** OFL 一道墙牌与钢轨分属两个区块，查候选时不读取邻区块方块，库咽喉不能当库牌。 */
  @Test
  void detectsWallDepotAcrossChunkBoundary() {
    World world = mock(World.class);
    UUID uid = UUID.randomUUID();
    when(world.getUID()).thenReturn(uid);
    Block rail = mock(Block.class);
    when(rail.getWorld()).thenReturn(world);
    when(rail.getX()).thenReturn(-512);
    when(rail.getY()).thenReturn(77);
    when(rail.getZ()).thenReturn(2335);
    var registry = new SignNodeRegistry();
    var depot =
        new SignNodeDefinition(
            NodeId.of("SURC:D:OFL:1"), NodeType.DEPOT, Optional.empty(), Optional.empty());
    registry.put(uid, "Towny", -513, 76, 2335, depot);
    assertEquals(depot, registry.guardSignNear(rail).orElseThrow().definition());
    registry.put(
        uid,
        "Towny",
        -513,
        76,
        2335,
        new SignNodeDefinition(
            NodeId.of("SURC:D:OFL:1:001"), NodeType.WAYPOINT, Optional.empty(), Optional.empty()));
    assertTrue(registry.guardSignNear(rail).isEmpty());
    var throat =
        new SignNodeDefinition(
            NodeId.of("SURC:D:OFL:1:001"),
            NodeType.WAYPOINT,
            Optional.empty(),
            Optional.of(
                org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointMetadata.depotThroat(
                    "SURC", "OFL", 1, "001")));
    registry.put(uid, "Towny", -513, 76, 2335, throat);
    assertEquals(throat, registry.guardSignNear(rail).orElseThrow().definition());
    verify(world, never()).getBlockAt(anyInt(), anyInt(), anyInt());
  }

  /** HHU 004 为轨枕南侧挂墙牌，保护查询不加载区块且不可遮挡站台保护。 */
  @Test
  void intervalCandidateDoesNotMaskStation() {
    var world = mock(World.class);
    var rail = mock(Block.class);
    var id = UUID.randomUUID();
    when(world.getUID()).thenReturn(id);
    when(rail.getWorld()).thenReturn(world);
    when(rail.getX()).thenReturn(272);
    when(rail.getY()).thenReturn(77);
    when(rail.getZ()).thenReturn(997);
    var registry = new SignNodeRegistry();
    var wp =
        new SignNodeDefinition(
            NodeId.of("SURC:ZKW:HHU:1:004"),
            NodeType.WAYPOINT,
            Optional.empty(),
            Optional.of(
                org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointMetadata.interval(
                    "SURC", "ZKW", "HHU", 1, "004")));
    registry.put(id, "Towny", 272, 76, 998, wp);
    assertEquals(wp, registry.guardSignNear(rail).orElseThrow().definition());
    var station =
        new SignNodeDefinition(
            NodeId.of("SURC:S:HHU:1"), NodeType.STATION, Optional.empty(), Optional.empty());
    registry.put(id, "Towny", 272, 75, 997, station);
    assertEquals(station, registry.guardSignNear(rail).orElseThrow().definition());
    verify(world, never()).getBlockAt(anyInt(), anyInt(), anyInt());
  }

  /** 复现两条交路从 TPC 二道终到 NTA，计划占位为一道，实际进路已选二道。 */
  @Test
  void selectedNtaTwoMustNotBeReplacedByItsPlaceholder() {
    var one = NodeId.of("SURC:S:NTA:1");
    var two = NodeId.of("SURC:S:NTA:2");
    for (int sequence : new int[] {16, 18}) {
      var stop =
          new RouteStop(
              UUID.randomUUID(),
              sequence,
              Optional.empty(),
              Optional.empty(),
              Optional.of(sequence == 16 ? 20 : 30),
              RouteStopPassType.TERMINATE,
              Optional.of("DYNAMIC:SURC:S:NTA"));
      assertTrue(StationRailGuard.matchesStation(stop, two, two, true));
      assertFalse(StationRailGuard.matchesStation(stop, one, two, true));
      assertFalse(StationRailGuard.matchesStation(stop, one, one, false));
      assertFalse(StationRailGuard.matchesStation(stop, two, two, false));
      var other = NodeId.of("SURC:S:TPC:2");
      assertFalse(StationRailGuard.matchesStation(stop, other, other, true));
    }
  }

  /** 原生站牌已经推进、列车改名或换线时丢弃补触发。 */
  @Test
  void discardAfterArrivalOrRebinding() {
    UUID id = UUID.randomUUID();
    var prior = entry("MT", id, 15);
    assertTrue(StationRailGuard.sameLeg(prior, entry("MT", id, 15)));
    assertFalse(StationRailGuard.sameLeg(prior, entry("MT", id, 16)));
    assertFalse(StationRailGuard.sameLeg(prior, entry("MT", UUID.randomUUID(), 15)));
    assertFalse(StationRailGuard.sameLeg(prior, entry("WS", id, 15)));
  }

  private RouteProgressEntry entry(String name, UUID id, int index) {
    return new RouteProgressEntry(
        name,
        id,
        RouteId.of("SURC:MT:3O"),
        index,
        Optional.empty(),
        Optional.empty(),
        SignalAspect.PROCEED,
        Instant.EPOCH);
  }
}
