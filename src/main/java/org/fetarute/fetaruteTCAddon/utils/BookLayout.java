package org.fetarute.fetaruteTCAddon.utils;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.inventory.meta.BookMeta;
import org.fetarute.fetaruteTCAddon.display.hud.HudTextWidth;

/** 书页按原版 114 像素、14 行估算。编辑书预留三行与右侧余量；只在逻辑行之间翻页， 避免客户端的软折行进入交路、模板或运行计划正文。阅读书允许段内翻页。 */
public final class BookLayout {
  private static final int WIDTH = 108;
  private static final int EDIT_ROWS = 11;
  private static final int MAX_PAGES = 100;

  private BookLayout() {}

  /** 返回一行结束后的 UTF-16 下标，优先在空格处换行，完整保留代理对。 */
  private static int next(String text, int start, BitSet bold) {
    int width = 0;
    int space = -1;
    for (int i = start; i < text.length(); ) {
      int cp = text.codePointAt(i);
      if (cp == '\n') {
        return i + 1;
      }
      if (cp == ' ') {
        space = i + 1;
      }
      width += HudTextWidth.advance(cp) + (bold.get(i) ? 1 : 0);
      if (width > WIDTH) {
        return space > start ? space : i;
      }
      i += Character.charCount(cp);
    }
    return text.length();
  }

  private static final BitSet PLAIN = new BitSet();

  private static int rows(String line) {
    int count = 0;
    for (int i = 0; i < line.length(); i = next(line, i, PLAIN)) {
      count++;
    }
    return Math.max(1, count);
  }

  /** 即使输入包含显式换行或空白页，也保留行序；超长单行交由写入前检查拒绝。 */
  public static List<String> pages(List<String> lines) {
    List<String> result = new ArrayList<>();
    List<String> page = new ArrayList<>();
    int used = 0;
    for (String source : lines) {
      for (String line :
          (source == null ? "" : source)
              .replace("\r\n", "\n")
              .replace('\r', '\n')
              .split("\n", -1)) {
        int height = rows(line);
        if (used > 0 && used + height > EDIT_ROWS) {
          result.add(String.join("\n", page));
          page.clear();
          used = 0;
        }
        page.add(line);
        used += height;
      }
    }
    result.add(String.join("\n", page));
    return result;
  }

  /** 保留手动分页，重新分配会溢出的旧页。无法完整写入时不修改原书。 */
  public static boolean write(
      BookMeta meta, List<Component> input, CommandSender sender, LocaleManager locale) {
    List<Component> result = new ArrayList<>();
    for (Component source : input) {
      String text = PlainTextComponentSerializer.plainText().serialize(source);
      for (String page : pages(List.of(text))) {
        if (result.size() >= MAX_PAGES || page.length() >= 1024 || rows(page) > EDIT_ROWS) {
          sender.sendMessage(locale.component("book.overflow"));
          return false;
        }
        result.add(Component.text(page));
      }
    }
    meta.pages(result);
    return true;
  }

  /** 保留阅读书的标题、颜色和事件，优先在段落之间分页。 */
  public static List<Component> readingPages(Component source) {
    List<TextComponent> spans = new ArrayList<>();
    collect(source, Style.empty(), spans);
    StringBuilder body = new StringBuilder();
    BitSet bold = new BitSet();
    for (TextComponent span : spans) {
      if (span.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE) {
        bold.set(body.length(), body.length() + span.content().length());
      }
      body.append(span.content());
    }
    String text = body.toString();
    List<Component> result = new ArrayList<>();
    for (int start = 0; start < text.length(); ) {
      int end = start;
      for (int row = 0; row < 13 && end < text.length(); row++) {
        end = next(text, end, bold);
      }
      // 证照正面恰好 14 行时整页保留，不把最后一行单独挤到背面。
      if (start == 0 && next(text, end, bold) == text.length()) {
        return List.of(source);
      }
      if (end < text.length()) {
        int paragraph = text.lastIndexOf('\n', end - 1);
        int sentence = Math.max(text.lastIndexOf("。", end - 1), text.lastIndexOf(". ", end - 2));
        int breakAt = Math.max(paragraph, sentence);
        if (breakAt > start + (end - start) / 2) {
          end = breakAt + 1;
          while (end < text.length() && end < breakAt + 3 && text.charAt(end) == ' ') {
            end++;
          }
        }
      }
      var page = Component.text();
      int offset = 0;
      for (TextComponent span : spans) {
        int left = Math.max(0, start - offset);
        int right = Math.min(span.content().length(), end - offset);
        if (left < right) {
          page.append(span.content(span.content().substring(left, right)));
        }
        offset += span.content().length();
        if (offset >= end) {
          break;
        }
      }
      result.add(page.build());
      start = end;
    }
    return result.isEmpty() ? List.of(source) : result;
  }

  private static void collect(Component node, Style parent, List<TextComponent> spans) {
    Style style = node.style().merge(parent, Style.Merge.Strategy.IF_ABSENT_ON_TARGET);
    if (node instanceof TextComponent text && !text.content().isEmpty()) {
      spans.add(Component.text(text.content(), style));
    }
    for (Component child : node.children()) {
      collect(child, style, spans);
    }
  }
}
