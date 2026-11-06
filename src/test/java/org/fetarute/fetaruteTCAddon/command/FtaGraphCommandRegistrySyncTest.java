package org.fetarute.fetaruteTCAddon.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.World;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.junit.jupiter.api.Test;

/** TCC 节点搬到别的轨道方块后重建：注册表只留实地位置，出车和按节点找位置才不会拿到旧坐标。 */
class FtaGraphCommandRegistrySyncTest {

  @Test
  void aRebuildLeavesOnlyTheActualLocationOfAMovedNode() {
    NodeId depot = NodeId.of("SURN:D:DEP:1");
    UUID worldId = UUID.randomUUID();
    World world = mock(World.class);
    when(world.getUID()).thenReturn(worldId);
    when(world.getName()).thenReturn("world");
    SignNodeRegistry registry = new SignNodeRegistry();
    registry.put(
        worldId,
        "world",
        1,
        64,
        1,
        new SignNodeDefinition(depot, NodeType.DEPOT, Optional.empty(), Optional.empty()));
    FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
    when(plugin.getDataFolder()).thenReturn(new File("build/tmp/registry-sync"));
    when(plugin.getSignNodeRegistry()).thenReturn(registry);

    new FtaGraphCommand(plugin)
        .syncSignNodeRegistry(
            world,
            List.of(
                new RailNodeRecord(
                    worldId,
                    depot,
                    NodeType.DEPOT,
                    9,
                    64,
                    9,
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty())));

    assertEquals(1, registry.snapshotInfos().size());
    assertEquals(9, registry.findByNodeId(depot, null).orElseThrow().x());
  }
}
