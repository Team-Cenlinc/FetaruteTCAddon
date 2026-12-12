package org.fetarute.fetaruteTCAddon.dispatcher.sign;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 命令写实体牌子：先发改牌事件走建牌流程，没被拒才写进牌子。 */
class RealSignWriterTest {

  private static final PlainTextComponentSerializer PLAIN =
      PlainTextComponentSerializer.plainText();
  private static final String[] LINES = {"[+train]", "autostation", "SURC:S:PPK:1", ""};

  private final Block target = mock(Block.class);
  private final Sign sign = mock(Sign.class);
  private final SignSide front = mock(SignSide.class);
  private final Player player = mock(Player.class);
  private final PluginManager events = mock(PluginManager.class);

  RealSignWriterTest() {
    when(target.getState()).thenReturn(sign);
    when(sign.getSide(Side.FRONT)).thenReturn(front);
  }

  @Test
  void theChangeEventCarriesTheLinesAndTheTextIsWrittenAfterIt() {
    List<SignChangeEvent> fired = onEvent(change -> {});

    assertEquals(
        RealSignWriter.Outcome.WRITTEN, RealSignWriter.write(target, player, LINES, events));

    assertEquals(1, fired.size());
    SignChangeEvent change = fired.get(0);
    assertSame(target, change.getBlock());
    assertSame(player, change.getPlayer());
    assertEquals(Side.FRONT, change.getSide());
    assertEquals(List.of(LINES), plainLines(change.lines()));
    assertEquals(List.of(LINES), writtenLines());
    verify(sign).update(true, false);
  }

  /** 监听者改过的文本照写，和服务器在改牌事件之后写入的一致。 */
  @Test
  void linesChangedByListenersAreWritten() {
    onEvent(change -> change.line(3, Component.text("N")));

    RealSignWriter.write(target, player, LINES, events);

    assertEquals(List.of("[+train]", "autostation", "SURC:S:PPK:1", "N"), writtenLines());
  }

  /** 建牌被拒（重名、没有权限等）：牌子不动。 */
  @Test
  void aCancelledChangeLeavesTheSignAlone() {
    onEvent(change -> change.setCancelled(true));

    assertEquals(
        RealSignWriter.Outcome.REJECTED, RealSignWriter.write(target, player, LINES, events));

    verify(front, never()).line(anyInt(), any());
    verify(sign, never()).update(anyBoolean(), anyBoolean());
  }

  @Test
  void aBlockThatIsNotASignFiresNothing() {
    when(target.getState()).thenReturn(mock(BlockState.class));

    assertEquals(
        RealSignWriter.Outcome.NOT_A_SIGN, RealSignWriter.write(target, player, LINES, events));

    verify(events, never()).callEvent(any());
  }

  private List<SignChangeEvent> onEvent(Consumer<SignChangeEvent> listener) {
    List<SignChangeEvent> fired = new ArrayList<>();
    doAnswer(
            invocation -> {
              SignChangeEvent change = invocation.getArgument(0);
              fired.add(change);
              listener.accept(change);
              return null;
            })
        .when(events)
        .callEvent(any(Event.class));
    return fired;
  }

  private List<String> writtenLines() {
    List<String> written = new ArrayList<>();
    for (int i = 0; i < LINES.length; i++) {
      ArgumentCaptor<Component> line = ArgumentCaptor.forClass(Component.class);
      verify(front).line(eq(i), line.capture());
      written.add(PLAIN.serialize(line.getValue()));
    }
    return written;
  }

  private static List<String> plainLines(List<Component> lines) {
    return lines.stream().map(PLAIN::serialize).toList();
  }
}
