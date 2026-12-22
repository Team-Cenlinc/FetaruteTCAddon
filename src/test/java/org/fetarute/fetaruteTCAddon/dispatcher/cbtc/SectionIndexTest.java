package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import static org.junit.jupiter.api.Assertions.*;

import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.junit.jupiter.api.Test;

/** 在真实 RailPath 上验证局部投影，坐标接近不能代替股道一致。 */
class SectionIndexTest {
  @Test
  void longClassicTrackIncludesPartialEndpoints() {
    var index = new SectionIndex(false);
    var path = RailPath.create(new Vector(0, 0.5, 0.5), new Vector(1, 0.5, 0.5));
    for (int x = 0; x <= 640; x++) {
      index.add(
          new RailBlockPos(x, 64, 0),
          path,
          true,
          x == 0 ? 0.5 : 0,
          x == 640 ? 0.5 : 1,
          java.util.Set.of());
    }
    assertEquals(640, index.length());
    var rail = new RailBlockPos(400, 64, 0);
    var pos = new Vector(400.75, 64.5, 0.5);
    var dir = new Vector(1, 0, 0);
    assertEquals(400.25, index.locate(rail, path, pos, dir).orElseThrow().metres());
    assertTrue(index.locate(new RailBlockPos(400, 64, 1), path, pos, dir).isEmpty());
    assertTrue(index.locate(rail, path, pos.clone().add(new Vector(0, 1, 0)), dir).isEmpty());
    var other = RailPath.create(new Vector(0, 0.5, 0.5), new Vector(1, 1.5, 0.5));
    assertTrue(index.locate(rail, other, pos, dir).isEmpty());
    assertThrows(
        IllegalArgumentException.class,
        () -> index.add(rail, path, true, 0, 1, java.util.Set.of()));
    index.verifyReverse(240, rail, path, false);
    assertThrows(IllegalArgumentException.class, () -> index.verifyReverse(240, rail, path, true));
    assertThrows(IllegalArgumentException.class, () -> index.verifyReverse(241, rail, path, false));
  }

  @Test
  void tccUsesArcLengthAndLocalTangentOnHairpin() {
    var index = new SectionIndex(true);
    var path =
        RailPath.create(
            new Vector(), new Vector(20, 0, 0), new Vector(20, 3, 4), new Vector(0, 3, 4));
    var rail = new RailBlockPos(10, 64, 20);
    index.add(rail, path, false, 44, 1, java.util.Set.of());
    assertEquals(43, index.length(), 1e-9);
    var p = index.locate(rail, path, new Vector(20, 67, 24), new Vector(1, 0, 0)).orElseThrow();
    assertEquals(9, p.metres(), 1e-9);
    assertTrue(p.direction() > 0);
    var q = index.locate(rail, path, new Vector(20, 64, 20), new Vector(1, 0, 0)).orElseThrow();
    assertEquals(34, q.metres(), 1e-9);
    assertTrue(q.direction() < 0);
  }
}
