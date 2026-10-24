package org.fetarute.fetaruteTCAddon.integration.tcc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import java.util.List;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

/** 编辑保护与自动闭塞必须使用相同的两层轨道依赖范围。 */
final class TccTrackDependenciesTest {

  @Test
  void includesTwoLayersAndTerminatesOnBackEdges() {
    TrackNode root = mock(TrackNode.class);
    TrackNode first = mock(TrackNode.class);
    TrackNode second = mock(TrackNode.class);
    TrackNode third = mock(TrackNode.class);
    when(root.getNeighbours()).thenReturn(List.of(first));
    when(first.getNeighbours()).thenReturn(List.of(root, second));
    when(second.getNeighbours()).thenReturn(List.of(first, third));
    when(third.getNeighbours()).thenReturn(List.of(second));

    assertEquals(List.of(root, first, second), TccTrackDependencies.affectedNodes(List.of(root)));
  }

  @Test
  void doesNotLoseTheShorterDependencyPathFromAnotherSeed() {
    TrackNode root = mock(TrackNode.class);
    TrackNode first = mock(TrackNode.class);
    TrackNode shared = mock(TrackNode.class);
    TrackNode fourth = mock(TrackNode.class);
    TrackNode fifth = mock(TrackNode.class);
    when(root.getNeighbours()).thenReturn(List.of(first));
    when(first.getNeighbours()).thenReturn(List.of(root, shared));
    when(shared.getNeighbours()).thenReturn(List.of(first, fourth));
    when(fourth.getNeighbours()).thenReturn(List.of(shared, fifth));
    when(fifth.getNeighbours()).thenReturn(List.of(fourth));

    assertEquals(
        List.of(root, shared, first, fourth, fifth),
        TccTrackDependencies.affectedNodes(List.of(root, shared)));
  }

  @Test
  void keepsDistinctNodesAtTheSamePositionButDeduplicatesTheSameObject() {
    TrackNode first = mock(TrackNode.class);
    TrackNode second = mock(TrackNode.class);
    when(first.getPosition()).thenReturn(new Vector(8.5, 64, 0.5));
    when(second.getPosition()).thenReturn(new Vector(8.5, 64, 0.5));
    when(first.getNeighbours()).thenReturn(List.of(second));
    when(second.getNeighbours()).thenReturn(List.of(first));

    assertEquals(List.of(first, second), TccTrackDependencies.affectedNodes(List.of(first, first)));
  }
}
