package org.fetarute.fetaruteTCAddon.coupler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.SignActionHeader;
import com.bergerkiller.bukkit.tc.rails.RailLookup;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import org.bukkit.block.Block;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.NodeSignRailLookup;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/** 拆挂后重新触发车站牌子：注册位置上的实体牌子和 TCC 虚拟牌子一样按节点 ID 核对。 */
class StationSignTriggerTest {

  private static final NodeId PLATFORM = NodeId.of("SURC:S:PPK:1");

  /** 两面都看：写着这个站台的是背面，就按背面触发。 */
  @Test
  void aRealSignNamingThePlatformOnTheBackIsTriggeredFromTheBack() {
    Block block = mock(Block.class);
    Sign sign =
        sign(
            side("[train]", "autostation", "SURC:S:PPK:2", "N"),
            side("[train]", "autostation", PLATFORM.value(), "S"));
    when(block.getState()).thenReturn(sign);
    RailLookup.TrackedSign back = mock(RailLookup.TrackedSign.class);

    try (MockedStatic<SignActionHeader> headers = trainHeader();
        MockedStatic<RailLookup.TrackedSign> tracked = mockStatic(RailLookup.TrackedSign.class)) {
      tracked.when(() -> RailLookup.TrackedSign.forRealSign(block, false, null)).thenReturn(back);

      assertEquals(Optional.of(back), StationSignTrigger.signAt(block, PLATFORM));
    }
  }

  /** 位置上的实体牌子写的是别的站台：不能拿它去触发。 */
  @Test
  void aRealSignOfAnotherPlatformIsNotTriggered() {
    Block block = mock(Block.class);
    Sign sign = sign(side("[train]", "autostation", "SURC:S:PPK:2", "N"), side("", "", "", ""));
    when(block.getState()).thenReturn(sign);

    try (MockedStatic<SignActionHeader> headers = trainHeader();
        MockedStatic<RailLookup.TrackedSign> tracked = mockStatic(RailLookup.TrackedSign.class);
        MockedStatic<NodeSignRailLookup> lookup = mockStatic(NodeSignRailLookup.class)) {
      lookup
          .when(() -> NodeSignRailLookup.findVirtualSign(block, PLATFORM))
          .thenReturn(Optional.empty());

      assertTrue(StationSignTrigger.signAt(block, PLATFORM).isEmpty());
      tracked.verifyNoInteractions();
    }
  }

  /** TCC 节点牌子没有牌子方块：从注册的轨道方块上取虚拟牌子。 */
  @Test
  void aVirtualSignIsTakenFromTheRail() {
    Block rail = mock(Block.class);
    RailLookup.TrackedSign virtual = mock(RailLookup.TrackedSign.class);

    try (MockedStatic<NodeSignRailLookup> lookup = mockStatic(NodeSignRailLookup.class)) {
      lookup
          .when(() -> NodeSignRailLookup.findVirtualSign(rail, PLATFORM))
          .thenReturn(Optional.of(virtual));

      assertEquals(Optional.of(virtual), StationSignTrigger.signAt(rail, PLATFORM));
    }
  }

  private static MockedStatic<SignActionHeader> trainHeader() {
    SignActionHeader header = mock(SignActionHeader.class);
    when(header.isTrain()).thenReturn(true);
    MockedStatic<SignActionHeader> headers = mockStatic(SignActionHeader.class);
    headers.when(() -> SignActionHeader.parse("[train]")).thenReturn(header);
    return headers;
  }

  private static Sign sign(SignSide front, SignSide back) {
    Sign sign = mock(Sign.class);
    when(sign.getSide(Side.FRONT)).thenReturn(front);
    when(sign.getSide(Side.BACK)).thenReturn(back);
    return sign;
  }

  private static SignSide side(String... lines) {
    SignSide side = mock(SignSide.class);
    for (int i = 0; i < lines.length; i++) {
      when(side.line(i)).thenReturn(Component.text(lines[i]));
    }
    return side;
  }
}
