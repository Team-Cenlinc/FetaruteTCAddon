package org.fetarute.fetaruteTCAddon.integration.tcc;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.bergerkiller.bukkit.coasters.TCCoasters;
import com.bergerkiller.bukkit.coasters.rails.TrackRailsSection;
import com.bergerkiller.bukkit.coasters.rails.TrackRailsSectionsAtPosition;
import com.bergerkiller.bukkit.coasters.rails.TrackRailsWorld;
import com.bergerkiller.bukkit.coasters.rails.single.TrackRailsSingleNodeElement;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.coasters.tracks.TrackNodeState;
import com.bergerkiller.bukkit.coasters.world.CoasterWorld;
import com.bergerkiller.bukkit.common.bases.IntVector3;
import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.PluginManager;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.junit.jupiter.api.Test;

class TccTrackGeometryReaderTest {
  @Test
  void changedGeneratedRailPathCannotReuseTheSameControlPointEvidence() {
    var world = mock(World.class);
    var block = mock(Block.class);
    when(world.getBlockAt(1, 64, 0)).thenReturn(block);
    var coasters = mock(TCCoasters.class);
    when(coasters.getDescription())
        .thenReturn(new PluginDescriptionFile("TCCoasters", "test", "Main"));
    var coasterWorld = mock(CoasterWorld.class);
    var rails = mock(TrackRailsWorld.class);
    when(coasters.getCoasterWorld(world)).thenReturn(coasterWorld);
    when(coasterWorld.getRails()).thenReturn(rails);
    var at = mock(TrackRailsSectionsAtPosition.class);
    var element = mock(TrackRailsSingleNodeElement.class);
    var node = mock(TrackNode.class);
    when(node.getState())
        .thenReturn(TrackNodeState.create(new Vector(1, 64, 0), new Vector(0, 1, 0), null));
    when(element.node()).thenReturn(node);
    when(at.values()).thenReturn(List.of(element));
    when(rails.findAtBlock(block)).thenReturn(at);
    RailPath straight = RailPath.create(new Vector(0, 0, 0), new Vector(1, 0, 0));
    RailPath curve =
        RailPath.create(new Vector(0, 0, 0), new Vector(0.5, 0, 0.5), new Vector(1, 0, 0));
    var first =
        mock(
            TrackRailsSection.class,
            withSettings()
                .useConstructor(new IntVector3(1, 64, 0), straight, true)
                .defaultAnswer(CALLS_REAL_METHODS));
    var second =
        mock(
            TrackRailsSection.class,
            withSettings()
                .useConstructor(new IntVector3(1, 64, 0), curve, true)
                .defaultAnswer(CALLS_REAL_METHODS));
    var manager = mock(PluginManager.class);
    try (var bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
      doReturn(List.of(first)).when(element).options();
      String before = TccTrackGeometryReader.read(coasters, world, new RailFootprintCell(1, 64, 0));
      var reversed =
          mock(
              TrackRailsSection.class,
              withSettings()
                  .useConstructor(
                      new IntVector3(1, 64, 0),
                      RailPath.create(new Vector(1, 0, 0), new Vector(0, 0, 0)),
                      true)
                  .defaultAnswer(CALLS_REAL_METHODS));
      doReturn(List.of(reversed)).when(element).options();
      assertEquals(
          before,
          TccTrackGeometryReader.read(coasters, world, new RailFootprintCell(1, 64, 0)),
          "路径反向和连接选中顺序不应使未改动的轨道失效");
      doReturn(List.of(second)).when(element).options();
      String after = TccTrackGeometryReader.read(coasters, world, new RailFootprintCell(1, 64, 0));
      assertNotEquals(before, after);
      var ab = section(new Vector(-1, 0, 0), new Vector(), new Vector(1, 0, 0));
      var ac = section(new Vector(-1, 0, 0), new Vector(), new Vector(0, 0, 1));
      var bc = section(new Vector(1, 0, 0), new Vector(), new Vector(0, 0, 1));
      doReturn(List.of(ab, ac)).when(element).options();
      String beforeSwitch =
          TccTrackGeometryReader.read(coasters, world, new RailFootprintCell(1, 64, 0));
      doReturn(List.of(bc, ab)).when(element).options();
      assertEquals(
          beforeSwitch,
          TccTrackGeometryReader.read(coasters, world, new RailFootprintCell(1, 64, 0)),
          "扳道改变半段路径的配对，不改变全部连接的几何");
      verify(world, never()).getChunkAt(anyInt(), anyInt());
    }
  }

  private static TrackRailsSection section(Vector... points) {
    return mock(
        TrackRailsSection.class,
        withSettings()
            .useConstructor(new IntVector3(1, 64, 0), RailPath.create(points), true)
            .defaultAnswer(CALLS_REAL_METHODS));
  }
}
