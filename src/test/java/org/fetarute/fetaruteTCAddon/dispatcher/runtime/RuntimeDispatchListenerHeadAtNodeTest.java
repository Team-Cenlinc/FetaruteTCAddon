package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.SignActionHeader;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import com.bergerkiller.bukkit.tc.rails.RailLookup.TrackedSign;
import com.bergerkiller.bukkit.tc.signactions.SignActionType;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.autoblock.AutoBlockSign;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/** TCC 牌子的事件要等车头走到节点才推进调度。 */
class RuntimeDispatchListenerHeadAtNodeTest {

  private final RuntimeDispatchService dispatch = mock(RuntimeDispatchService.class);
  private final SignActionEvent event = mock(SignActionEvent.class);
  private final List<Runnable> deferred = new ArrayList<>();
  private RuntimeDispatchListener listener;

  @BeforeEach
  void setUp() {
    listener = new RuntimeDispatchListener(dispatch, task -> {});
    when(event.getAction()).thenReturn(SignActionType.GROUP_ENTER);
    when(event.hasGroup()).thenReturn(true);
  }

  private void depotSign() {
    TrackedSign sign = mock(TrackedSign.class);
    SignActionHeader header = mock(SignActionHeader.class);
    when(header.isTrain()).thenReturn(true);
    when(sign.getHeader()).thenReturn(header);
    when(sign.getLine(1)).thenReturn("depot");
    when(sign.getLine(2)).thenReturn("SURN:D:DEP:1");
    when(sign.getLine(3)).thenReturn("");
    when(event.getTrackedSign()).thenReturn(sign);
  }

  private void waitForTheHead() {
    when(dispatch.whenHeadAtNode(eq(event), any()))
        .thenAnswer(
            call -> {
              deferred.add(call.getArgument(1));
              return true;
            });
  }

  @Test
  void aDeferredSignAdvancesTheDispatchOnlyWhenTheHeadArrives() {
    depotSign();
    waitForTheHead();

    listener.onSignAction(event);

    verify(dispatch, never()).handleProgressTrigger(eq(event), any());
    assertEquals(1, deferred.size());

    deferred.get(0).run();

    verify(dispatch, times(1)).handleProgressTrigger(eq(event), any());
  }

  /** 不用等（普通牌子）时当场推进，与从前一样。 */
  @Test
  void anOrdinarySignAdvancesRightAway() {
    depotSign();

    listener.onSignAction(event);

    verify(dispatch, times(1)).handleProgressTrigger(eq(event), any());
  }

  /** 自动闭塞点按真实里程越点，事件来时车头就在点上，不排队。 */
  @Test
  void anAutoBlockPointIsNeverDeferred() {
    AutoBlockSign sign = mock(AutoBlockSign.class);
    when(sign.definition())
        .thenReturn(
            new SignNodeDefinition(
                NodeId.of("AUTO:world:1:64:1"),
                NodeType.AUTO_BLOCK,
                Optional.empty(),
                Optional.empty()));
    when(event.getTrackedSign()).thenReturn(sign);

    listener.onSignAction(event);

    verify(dispatch, never()).whenHeadAtNode(any(), any());
    InOrder order = inOrder(dispatch);
    order.verify(dispatch).flushNodeArrivals(event);
    order.verify(dispatch).handleProgressTrigger(eq(event), any());
  }

  /** 道岔要赶在 TrainCarts 选路之前改好目的地，不能等；前面排着的节点先处理，不能落在后面。 */
  @Test
  void aSwitcherIsHandledRightAwayAfterWhatIsQueuedBeforeIt() {
    TrackedSign sign = mock(TrackedSign.class);
    SignActionHeader header = mock(SignActionHeader.class);
    when(header.isTrain()).thenReturn(true);
    when(sign.getHeader()).thenReturn(header);
    when(sign.getLine(1)).thenReturn("switcher");
    when(sign.getLine(2)).thenReturn("");
    when(sign.getLine(3)).thenReturn("");
    World world = mock(World.class);
    when(world.getName()).thenReturn("world");
    Block rail = mock(Block.class);
    when(rail.getWorld()).thenReturn(world);
    RailPiece piece = mock(RailPiece.class);
    when(piece.block()).thenReturn(rail);
    when(sign.getRail()).thenReturn(piece);
    when(event.getTrackedSign()).thenReturn(sign);

    listener.onSignAction(event);

    verify(dispatch, never()).whenHeadAtNode(any(), any());
    InOrder order = inOrder(dispatch);
    order.verify(dispatch).flushNodeArrivals(event);
    order.verify(dispatch).handleProgressTrigger(eq(event), any());
  }
}
