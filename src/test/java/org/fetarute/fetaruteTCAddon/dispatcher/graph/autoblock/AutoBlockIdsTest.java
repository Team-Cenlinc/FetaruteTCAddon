package org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.junit.jupiter.api.Test;

/** 自动闭塞点 ID：AUTO:世界名:x:y:z，可回解析锚点方块。 */
class AutoBlockIdsTest {

  @Test
  void nodeIdEncodesWorldAndAnchorBlock() {
    NodeId id = AutoBlockIds.nodeIdFor("world", new RailBlockPos(1, 64, -3));

    assertEquals("AUTO:world:1:64:-3", id.value());
    assertTrue(AutoBlockIds.isAutoBlock(id));
    assertEquals(Optional.of(new RailBlockPos(1, 64, -3)), AutoBlockIds.tryParseAnchorBlock(id));
  }

  @Test
  void worldNameContainingColonStillParsesTheLastThreeSegments() {
    NodeId id = AutoBlockIds.nodeIdFor("my:world", new RailBlockPos(-7, 12, 40));

    assertEquals(Optional.of(new RailBlockPos(-7, 12, 40)), AutoBlockIds.tryParseAnchorBlock(id));
  }

  @Test
  void otherIdsAreNotAutoBlocks() {
    assertFalse(AutoBlockIds.isAutoBlock(NodeId.of("SURN:PTK:GPT:1:00")));
    assertFalse(AutoBlockIds.isAutoBlock(NodeId.of("SWITCHER:world:1:64:3")));
    assertFalse(AutoBlockIds.isAutoBlock(null));
    assertTrue(AutoBlockIds.tryParseAnchorBlock(NodeId.of("SURN:PTK:GPT:1:00")).isEmpty());
  }

  @Test
  void malformedAutoIdYieldsNoAnchor() {
    assertTrue(AutoBlockIds.tryParseAnchorBlock(NodeId.of("AUTO:world:x:y:z")).isEmpty());
    assertTrue(AutoBlockIds.tryParseAnchorBlock(NodeId.of("AUTO:1:2:3")).isEmpty());
  }

  @Test
  void settingsRejectTooShortSpacingAndDeriveMinGap() {
    assertThrows(IllegalArgumentException.class, () -> new AutoBlockSettings(true, 31));
    assertEquals(8.0, new AutoBlockSettings(true, 32).minGapBlocks());
    assertEquals(32.0, AutoBlockSettings.defaults().minGapBlocks());
    assertTrue(AutoBlockSettings.defaults().enabled());
    assertFalse(AutoBlockSettings.disabled().enabled());
  }
}
