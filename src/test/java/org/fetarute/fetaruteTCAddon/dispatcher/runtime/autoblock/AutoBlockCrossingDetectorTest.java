package org.fetarute.fetaruteTCAddon.dispatcher.runtime.autoblock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/** 越过检测的弯道区块查找与异常兜底。 */
class AutoBlockCrossingDetectorTest {

  @Test
  void chunkSearchCoversAnchorOnTheLastRowOfThePreviousChunk() {
    // tick 两端在下一区块时，真实弯道仍可能经过上一区块内的锚点。
    Vector previous = new Vector(16.1, 64.0, 0.5);
    Vector current = new Vector(16.5, 64.0, 0.5);

    List<int[]> chunks = AutoBlockCrossingDetector.chunksNear(previous, current);

    assertTrue(chunks.stream().anyMatch(chunk -> chunk[0] == 0 && chunk[1] == 0));
    assertTrue(chunks.stream().anyMatch(chunk -> chunk[0] == 1 && chunk[1] == 0));
  }

  @Test
  void chunkSearchHandlesNegativeCoordinates() {
    List<int[]> chunks =
        AutoBlockCrossingDetector.chunksNear(
            new Vector(-0.4, 64, -0.4), new Vector(-0.2, 64, -0.2));

    assertTrue(chunks.stream().anyMatch(chunk -> chunk[0] == -1 && chunk[1] == -1));
    assertTrue(chunks.stream().anyMatch(chunk -> chunk[0] == 0 && chunk[1] == 0));
  }

  @Test
  void runtimeFailureSkipsTheTickAndKeepsRunning() {
    RailGraphService service = mock(RailGraphService.class);
    World world = mock(World.class);
    when(service.getSnapshot(world)).thenThrow(new IllegalStateException("boom"));
    List<String> warnings = new ArrayList<>();
    AutoBlockCrossingDetector detector = new AutoBlockCrossingDetector(service, warnings::add);

    try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(Bukkit::getWorlds).thenReturn(List.of(world));
      detector.run();
      detector.run();
    }

    assertFalse(detector.isDisabled());
    assertEquals(2, detector.diagnostics().failures());
    assertEquals("tick", detector.diagnostics().lastFailure().orElseThrow().scope());
    assertEquals(1, warnings.size(), "同类出错限频告警：" + warnings);
    verify(service, times(2)).getSnapshot(world);
  }

  @Test
  void linkageErrorDisablesTheDetector() {
    RailGraphService service = mock(RailGraphService.class);
    World world = mock(World.class);
    when(service.getSnapshot(world)).thenThrow(new NoSuchMethodError("RailState.railBlock"));
    List<String> warnings = new ArrayList<>();
    AutoBlockCrossingDetector detector = new AutoBlockCrossingDetector(service, warnings::add);

    try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(Bukkit::getWorlds).thenReturn(List.of(world));
      detector.run();
      detector.run();
    }

    // 与 TrainCarts 版本不兼容时每 tick 都会再错一次：停用，不再调用。
    assertTrue(detector.isDisabled());
    assertTrue(detector.diagnostics().disabled());
    assertEquals(1, detector.diagnostics().failures());
    assertTrue(
        detector
            .diagnostics()
            .lastFailure()
            .orElseThrow()
            .message()
            .contains("RailState.railBlock"));
    assertEquals(1, warnings.size(), warnings.toString());
    verify(service, times(1)).getSnapshot(world);
  }
}
