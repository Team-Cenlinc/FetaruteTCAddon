package org.fetarute.fetaruteTCAddon.utils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Collections;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.inventory.meta.BookMeta;
import org.junit.jupiter.api.Test;

class BookLayoutTest {
  @Test
  void wrapsVisuallyWithoutBreakingCommands() {
    List<String> lines =
        List.of("中文".repeat(24), "", "STOP SURC:S:LONG_PLATFORM:2 dwell=35", "点".repeat(60), "");
    var pages = BookLayout.pages(lines);
    assertEquals(2, pages.size());
    assertEquals(String.join("\n", lines), String.join("\n", pages));
    assertTrue(pages.get(0).contains(lines.get(2)));
    assertEquals(2, BookLayout.pages(Collections.nCopies(12, "a")).size());
    assertEquals(List.of("a\n\nb"), BookLayout.pages(List.of("a\r\n\r\nb")));
  }

  @Test
  void refusesOversizedBooksWithoutReplacingOriginal() {
    BookMeta meta = mock(BookMeta.class);
    CommandSender player = mock(CommandSender.class);
    LocaleManager locale = mock(LocaleManager.class);
    when(locale.component("book.overflow")).thenReturn(Component.text("too long"));
    assertFalse(BookLayout.write(meta, List.of(Component.text("点".repeat(133))), player, locale));
    assertFalse(
        BookLayout.write(meta, Collections.nCopies(101, Component.text("ok")), player, locale));
    verifyNoInteractions(meta);
    assertTrue(
        BookLayout.write(meta, Collections.nCopies(100, Component.text("ok")), player, locale));
  }

  @Test
  void keepsStyledReadingTextAcrossPages() {
    String body = "列检🚆".repeat(100);
    var pages = BookLayout.readingPages(Component.text(body).decorate(TextDecoration.BOLD));
    assertEquals(3, pages.size());
    assertEquals(
        body,
        PlainTextComponentSerializer.plainText().serialize(Component.empty().children(pages)));
    for (Component page : pages) {
      assertEquals(
          TextDecoration.State.TRUE, page.children().get(0).decoration(TextDecoration.BOLD));
      String text = PlainTextComponentSerializer.plainText().serialize(page);
      assertFalse(Character.isHighSurrogate(text.charAt(text.length() - 1)));
    }
  }
}
