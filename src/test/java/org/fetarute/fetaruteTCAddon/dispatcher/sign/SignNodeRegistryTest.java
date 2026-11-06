package org.fetarute.fetaruteTCAddon.dispatcher.sign;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointMetadata;
import org.junit.jupiter.api.Test;

class SignNodeRegistryTest {

  /** TCC 节点搬了位置：重建后只留实地位置，别的节点和别的世界不动。 */
  @Test
  void retainLocationsDropsTheOldPositionOfAMovedNode() {
    SignNodeRegistry registry = new SignNodeRegistry();
    UUID world = UUID.randomUUID();
    UUID otherWorld = UUID.randomUUID();
    SignNodeDefinition moved =
        new SignNodeDefinition(
            NodeId.of("SURN:D:DEP:1"), NodeType.DEPOT, Optional.empty(), Optional.empty());
    SignNodeDefinition unlisted =
        new SignNodeDefinition(
            NodeId.of("SURN:S:AAA:1"), NodeType.STATION, Optional.empty(), Optional.empty());
    registry.put(world, "world", 1, 64, 1, moved);
    registry.put(world, "world", 9, 64, 9, moved);
    registry.put(world, "world", 5, 64, 5, unlisted);
    registry.put(otherWorld, "other", 1, 64, 1, moved);

    registry.retainLocations(
        world,
        Map.of(
            moved.nodeId(),
            new org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos(9, 64, 9)));

    List<String> left =
        registry.snapshotInfos().values().stream()
            .map(
                info ->
                    (info.worldId().equals(world) ? "w:" : "o:")
                        + info.definition().nodeId().value()
                        + "@"
                        + info.x())
            .sorted()
            .toList();
    assertEquals(List.of("o:SURN:D:DEP:1@1", "w:SURN:D:DEP:1@9", "w:SURN:S:AAA:1@5"), left);
  }

  @Test
  // 放入、查询、删除应按坐标键生效
  void putGetRemove() {
    SignNodeRegistry registry = new SignNodeRegistry();
    World world = mock(World.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(world.getName()).thenReturn("world");
    var location = mock(Location.class);
    when(location.getWorld()).thenReturn(world);
    when(location.getBlockX()).thenReturn(1);
    when(location.getBlockY()).thenReturn(64);
    when(location.getBlockZ()).thenReturn(2);
    Block block = mock(Block.class);
    when(block.getLocation()).thenReturn(location);

    SignNodeDefinition definition =
        new SignNodeDefinition(
            NodeId.of("SURN:PTK:GPT:1:00"),
            NodeType.WAYPOINT,
            Optional.of("SURN:PTK:GPT:1:00"),
            Optional.of(WaypointMetadata.interval("SURN", "PTK", "GPT", 1, "00")));
    registry.put(block, definition);

    Optional<SignNodeDefinition> fetched = registry.get(block);
    assertTrue(fetched.isPresent());
    assertEquals(definition, fetched.get());

    registry.remove(block);
    assertFalse(registry.get(block).isPresent());
  }

  @Test
  void putByCoordinatesSupportsConflictDetection() {
    SignNodeRegistry registry = new SignNodeRegistry();
    UUID worldId = UUID.randomUUID();
    SignNodeDefinition definition =
        new SignNodeDefinition(
            NodeId.of("SURN:PTK:GPT:1:00"),
            NodeType.WAYPOINT,
            Optional.of("SURN:PTK:GPT:1:00"),
            Optional.of(WaypointMetadata.interval("SURN", "PTK", "GPT", 1, "00")));
    registry.put(worldId, "world", 1, 64, 2, definition);

    World world = mock(World.class);
    when(world.getUID()).thenReturn(worldId);
    when(world.getName()).thenReturn("world");
    var location = mock(Location.class);
    when(location.getWorld()).thenReturn(world);
    when(location.getBlockX()).thenReturn(1);
    when(location.getBlockY()).thenReturn(64);
    when(location.getBlockZ()).thenReturn(2);
    Block block = mock(Block.class);
    when(block.getLocation()).thenReturn(location);

    assertTrue(registry.get(block).isPresent());

    // 同一坐标应视为“自己”，不报冲突
    assertTrue(registry.findByNodeId(definition.nodeId(), block).isEmpty());

    // 不同坐标应能查到冲突
    var otherLocation = mock(Location.class);
    when(otherLocation.getWorld()).thenReturn(world);
    when(otherLocation.getBlockX()).thenReturn(9);
    when(otherLocation.getBlockY()).thenReturn(64);
    when(otherLocation.getBlockZ()).thenReturn(9);
    Block otherBlock = mock(Block.class);
    when(otherBlock.getLocation()).thenReturn(otherLocation);
    assertTrue(registry.findByNodeId(definition.nodeId(), otherBlock).isPresent());
  }

  @Test
  // snapshot 返回不可变视图，防止外部篡改内部状态
  void snapshotIsImmutable() {
    SignNodeRegistry registry = new SignNodeRegistry();
    World world = mock(World.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(world.getName()).thenReturn("world");
    var location = mock(Location.class);
    when(location.getWorld()).thenReturn(world);
    when(location.getBlockX()).thenReturn(1);
    when(location.getBlockY()).thenReturn(64);
    when(location.getBlockZ()).thenReturn(2);
    Block block = mock(Block.class);
    when(block.getLocation()).thenReturn(location);
    SignNodeDefinition definition =
        new SignNodeDefinition(
            NodeId.of("SURN:PTK:GPT:1:00"),
            NodeType.WAYPOINT,
            Optional.of("SURN:PTK:GPT:1:00"),
            Optional.of(WaypointMetadata.interval("SURN", "PTK", "GPT", 1, "00")));
    registry.put(block, definition);

    Map<String, SignNodeDefinition> snapshot = registry.snapshot();
    assertEquals(1, snapshot.size());

    // 修改快照不影响原始数据
    assertThrowsUnsupported(snapshot);
  }

  private void assertThrowsUnsupported(Map<String, SignNodeDefinition> snapshot) {
    assertThrows(UnsupportedOperationException.class, snapshot::clear);
  }

  @Test
  // 调试日志应包含节点 ID 与方块位置
  void debugLogsIncludeLocation() {
    List<String> logs = new ArrayList<>();
    SignNodeRegistry registry = new SignNodeRegistry(logs::add);
    World world = mock(World.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(world.getName()).thenReturn("world");
    var location = mock(Location.class);
    when(location.getWorld()).thenReturn(world);
    when(location.getBlockX()).thenReturn(1);
    when(location.getBlockY()).thenReturn(64);
    when(location.getBlockZ()).thenReturn(2);
    Block block = mock(Block.class);
    when(block.getLocation()).thenReturn(location);
    SignNodeDefinition definition =
        new SignNodeDefinition(
            NodeId.of("SURN:PTK:GPT:1:00"),
            NodeType.WAYPOINT,
            Optional.of("SURN:PTK:GPT:1:00"),
            Optional.of(WaypointMetadata.interval("SURN", "PTK", "GPT", 1, "00")));

    registry.put(block, definition);
    registry.remove(block);

    assertEquals(2, logs.size());
    assertTrue(logs.get(0).contains("SURN:PTK:GPT:1:00"));
    assertTrue(logs.get(0).contains("world (1,64,2)"));
    assertTrue(logs.get(1).contains("world (1,64,2)"));
  }
}
