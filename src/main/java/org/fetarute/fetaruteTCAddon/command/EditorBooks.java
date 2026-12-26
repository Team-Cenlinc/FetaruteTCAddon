package org.fetarute.fetaruteTCAddon.command;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.inventory.meta.BookMeta;
import org.fetarute.fetaruteTCAddon.utils.BookLayout;

/**
 * 书与笔编辑器的页面读写：编组方案书、运行计划书等「发书 → 玩家编辑 → define 读回」的命令共用。
 *
 * <p>书页一律按纯文本读写；颜色与格式不进正文。
 */
final class EditorBooks {

  private static final PlainTextComponentSerializer PLAIN_TEXT =
      PlainTextComponentSerializer.plainText();

  private EditorBooks() {}

  /**
   * 各页的纯文本，换行统一为 {@code \n}；空白页照样保留，页码与书里一致。
   *
   * @param meta 书
   * @return 各页文本
   */
  static List<String> pageTexts(BookMeta meta) {
    List<String> pages = new ArrayList<>();
    for (Component page : meta.pages()) {
      String text = page == null ? "" : PLAIN_TEXT.serialize(page);
      pages.add(text.replace("\r\n", "\n").replace('\r', '\n'));
    }
    return pages;
  }

  /**
   * 整本书按行展开，跳过空白页。
   *
   * @param meta 书
   * @return 各行
   */
  static List<String> lines(BookMeta meta) {
    List<String> lines = new ArrayList<>();
    for (String page : pageTexts(meta)) {
      if (!page.isEmpty()) {
        lines.addAll(List.of(page.split("\n", -1)));
      }
    }
    return lines;
  }

  /** 编辑书按显示宽度分页，正文保留原始逻辑行。 */
  static List<Component> pages(List<String> lines) {
    return BookLayout.pages(lines).stream().map(line -> (Component) Component.text(line)).toList();
  }
}
