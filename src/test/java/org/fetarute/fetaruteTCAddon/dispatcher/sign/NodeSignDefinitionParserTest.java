package org.fetarute.fetaruteTCAddon.dispatcher.sign;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.SignActionHeader;
import com.bergerkiller.bukkit.tc.rails.RailLookup.TrackedSign;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

final class NodeSignDefinitionParserTest {

  @Test
  void autostationRecordsDoorDirectionFromBukkitSign() {
    SignNodeDefinition def = parseBukkit("autostation", "SURC:S:PPK:1", "N").orElseThrow();

    assertEquals(NodeId.of("SURC:S:PPK:1"), def.nodeId());
    assertEquals(NodeType.STATION, def.nodeType());
    assertEquals(Optional.of("NORTH"), def.doorDirection());
  }

  @Test
  void autostationRecordsDoorDirectionFromTrackedSign() {
    assertEquals(
        Optional.of("BOTH"),
        parseTracked("autostation", "SURC:S:PPK:1", "BOTH").orElseThrow().doorDirection());
    assertEquals(
        Optional.of("SOUTH_WEST"),
        parseTracked("autostation", "SURC:S:PPK:1", " sw ").orElseThrow().doorDirection());
  }

  @Test
  void blankOrUnrecognizedDoorLineLeavesDoorDirectionEmpty() {
    for (String line3 : new String[] {"", "   ", "xyz", "NONE"}) {
      SignNodeDefinition bukkit = parseBukkit("autostation", "SURC:S:PPK:1", line3).orElseThrow();
      SignNodeDefinition tracked = parseTracked("autostation", "SURC:S:PPK:1", line3).orElseThrow();
      assertEquals(NodeId.of("SURC:S:PPK:1"), bukkit.nodeId(), "节点 ID 照常解析: " + line3);
      assertEquals(Optional.empty(), bukkit.doorDirection(), "Bukkit 牌子: " + line3);
      assertEquals(Optional.empty(), tracked.doorDirection(), "TCC 虚拟牌子: " + line3);
    }
  }

  @Test
  void nodeIdSplitAcrossLinesIsNotMistakenForDoorDirection() {
    String[][] splits = {{"SURC:S:PPK:", "1"}, {"SURC:S:", "PPK:1"}, {"SURC:S:PPK", ":12"}};
    for (String[] split : splits) {
      String expected = split[0] + split[1];
      SignNodeDefinition bukkit = parseBukkit("autostation", split[0], split[1]).orElseThrow();
      SignNodeDefinition tracked = parseTracked("autostation", split[0], split[1]).orElseThrow();
      assertEquals(NodeId.of(expected), bukkit.nodeId());
      assertEquals(NodeId.of(expected), tracked.nodeId());
      assertEquals(Optional.empty(), bukkit.doorDirection(), "拆行的 ID: " + expected);
      assertEquals(Optional.empty(), tracked.doorDirection(), "拆行的 ID: " + expected);
    }
  }

  @Test
  void waypointAndDepotSignsNeverRecordDoorDirection() {
    SignNodeDefinition waypoint = parseBukkit("waypoint", "SURC:PPK:GPT:1:00", "N").orElseThrow();
    SignNodeDefinition depot = parseTracked("depot", "SURC:D:DEP:1", "BOTH").orElseThrow();

    assertEquals(NodeType.WAYPOINT, waypoint.nodeType());
    assertEquals(Optional.empty(), waypoint.doorDirection());
    assertEquals(NodeType.DEPOT, depot.nodeType());
    assertEquals(Optional.empty(), depot.doorDirection());
  }

  /** 按节点 ID 核对实体牌子：两面分别看，正面写的是别的节点也不妨碍背面认出这个节点。 */
  @Test
  void sideOfChecksEachSideAgainstTheNodeId() {
    Sign sign = mock(Sign.class);
    SignSide front = side("autostation", "SURC:S:PPK:2", "N");
    SignSide back = side("autostation", "SURC:S:PPK:1", "S");
    when(sign.getSide(Side.FRONT)).thenReturn(front);
    when(sign.getSide(Side.BACK)).thenReturn(back);

    SignActionHeader header = trainHeader();
    try (MockedStatic<SignActionHeader> mocked = mockStatic(SignActionHeader.class)) {
      mocked.when(() -> SignActionHeader.parse("[train]")).thenReturn(header);

      assertEquals(
          NodeId.of("SURC:S:PPK:1"),
          NodeSignDefinitionParser.parseFromSide(sign, Side.BACK).orElseThrow().nodeId());
      assertEquals(
          Optional.of(Side.BACK), NodeSignDefinitionParser.sideOf(sign, NodeId.of("SURC:S:PPK:1")));
      assertEquals(
          Optional.of(Side.FRONT),
          NodeSignDefinitionParser.sideOf(sign, NodeId.of("SURC:S:PPK:2")));
      assertEquals(
          Optional.empty(), NodeSignDefinitionParser.sideOf(sign, NodeId.of("SURC:S:PPK:3")));
      assertEquals(Optional.empty(), NodeSignDefinitionParser.sideOf(null, NodeId.of("X")));
    }
  }

  private static SignSide side(String type, String line2, String line3) {
    SignSide view = mock(SignSide.class);
    when(view.line(0)).thenReturn(Component.text("[train]"));
    when(view.line(1)).thenReturn(Component.text(type));
    when(view.line(2)).thenReturn(Component.text(line2));
    when(view.line(3)).thenReturn(Component.text(line3));
    return view;
  }

  private static Optional<SignNodeDefinition> parseBukkit(String type, String line2, String line3) {
    Sign sign = mock(Sign.class);
    SignSide view = mock(SignSide.class);
    when(sign.getSide(Side.FRONT)).thenReturn(view);
    when(sign.getSide(Side.BACK)).thenReturn(view);
    when(view.line(0)).thenReturn(Component.text("[train]"));
    when(view.line(1)).thenReturn(Component.text(type));
    when(view.line(2)).thenReturn(Component.text(line2));
    when(view.line(3)).thenReturn(Component.text(line3));

    SignActionHeader header = trainHeader();
    try (MockedStatic<SignActionHeader> mocked = mockStatic(SignActionHeader.class)) {
      mocked.when(() -> SignActionHeader.parse("[train]")).thenReturn(header);
      return NodeSignDefinitionParser.parse(sign);
    }
  }

  private static Optional<SignNodeDefinition> parseTracked(
      String type, String line2, String line3) {
    TrackedSign trackedSign = mock(TrackedSign.class);
    SignActionHeader header = trainHeader();
    when(trackedSign.getHeader()).thenReturn(header);
    when(trackedSign.getLine(1)).thenReturn(type);
    when(trackedSign.getLine(2)).thenReturn(line2);
    when(trackedSign.getLine(3)).thenReturn(line3);
    return NodeSignDefinitionParser.parse(trackedSign);
  }

  private static SignActionHeader trainHeader() {
    SignActionHeader header = mock(SignActionHeader.class);
    when(header.isTrain()).thenReturn(true);
    when(header.isCart()).thenReturn(false);
    return header;
  }

  /** 改码复用建图解析器，保留拆行和第 4 行行为参数。 */
  @Test
  void renamePreservesDoorAndSplitLines() {
    var header = trainHeader();
    try (MockedStatic<SignActionHeader> mocked = mockStatic(SignActionHeader.class)) {
      mocked.when(() -> SignActionHeader.parse("[train]")).thenReturn(header);
      for (String[] lines :
          java.util.List.of(
              new String[] {"[train]", "autostation", "OP:S:A:1", "BOTH"},
              new String[] {"[train]", "autostation", "OP:S:New Town:1", "BOTH"},
              new String[] {"[train]", "autostation", "OP :S:X: 1", "BOTH"},
              new String[] {"[train]", "waypoint", "OP:A:B:", "1:01"},
              new String[] {"[train]", "depot", "OP:D:X:1", "OP:pattern"})) {
        var d = NodeSignDefinitionParser.parseLines(lines).orElseThrow();
        var old =
            new RailNodeRecord(
                UUID.randomUUID(),
                d.nodeId(),
                d.nodeType(),
                1,
                2,
                3,
                d.trainCartsDestination(),
                d.waypointMetadata());
        var next =
            new RailNodeRecord(
                old.worldId(),
                NodeId.of("NEW" + d.nodeId().value().substring(2)),
                d.nodeType(),
                1,
                2,
                3,
                d.trainCartsDestination(),
                d.waypointMetadata());
        var changed = NodeSignRename.replace(lines, old, next).orElseThrow();
        assertEquals("NEW" + lines[2].substring(2), changed[2]);
        assertEquals(lines[3], changed[3]);
        assertEquals(Optional.empty(), NodeSignRename.replace(changed, old, next));
      }
    }
  }

  @Test
  void sectionReadsTheCurrentVirtualSignAndRejectsUnreadableEntries() {
    var tracked = mock(TrackedSign.class);
    var header = trainHeader();
    when(tracked.getHeader()).thenReturn(header);
    when(tracked.getLine(1)).thenReturn("autostation");
    when(tracked.getLine(2)).thenReturn("31:S:KWR:1");
    when(tracked.getLine(3)).thenReturn("");
    var pos = new RailBlockPos(0, 70, 0);
    assertEquals(
        NodeId.of("31:S:KWR:1"),
        GraphSignParsers.parseSection(tracked, "Towny", pos).orElseThrow().nodeId());
    when(tracked.getHeader()).thenThrow(new IllegalStateException("跟踪项失效"));
    org.junit.jupiter.api.Assertions.assertThrows(
        IllegalStateException.class, () -> GraphSignParsers.parseSection(tracked, "Towny", pos));
  }
}
