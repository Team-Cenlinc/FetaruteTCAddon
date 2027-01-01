package org.fetarute.fetaruteTCAddon.command;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 补全时正在输入的一段逗号分隔列表（例如联编的几条线 {@code "MT,WS"}）。
 *
 * <p>逗号本身不分词。带空格的列表或已起引号的输入才需要引用。
 *
 * @param head 已写完的几个值连同末尾的逗号（{@code "MT,"}）；只有一个值时为空
 * @param prefix 正在写的最后一个值（小写，去掉首尾空白）
 * @param quoted 输入已经起了双引号
 */
record CommaListInput(String head, String prefix, boolean quoted) {

  /**
   * 解析当前参数的输入。
   *
   * @param token 当前参数已输入的文字（{@code CommandInput#lastRemainingToken()}）
   */
  static CommaListInput of(String token) {
    String body = token == null ? "" : token.trim();
    boolean quoted = body.startsWith("\"");
    if (quoted) {
      body =
          CommandUx.unquoteCommandArgument(
              body.length() > 1 && body.endsWith("\"") ? body : body + "\"");
    } else if (body.endsWith("\"")) {
      body = body.substring(0, body.length() - 1);
    }
    int comma = body.lastIndexOf(',');
    String head = comma < 0 ? "" : body.substring(0, comma + 1);
    String prefix = (comma < 0 ? body : body.substring(comma + 1)).trim();
    return new CommaListInput(head, prefix.toLowerCase(Locale.ROOT), quoted);
  }

  /** 什么都还没写：给占位符。 */
  boolean blank() {
    return head.isEmpty() && prefix.isEmpty() && !quoted;
  }

  /** 已写过的值（小写），候选不再重复给出。 */
  Set<String> chosen() {
    Set<String> out = new HashSet<>();
    for (String part : head.split(",")) {
      if (!part.isBlank()) {
        out.add(part.trim().toLowerCase(Locale.ROOT));
      }
    }
    return out;
  }

  /** 多值候选同时提供继续输入下一项的写法，保留已起的引号。 */
  List<String> complete(String value) {
    String list = CommandUx.suggestion(head + value, quoted);
    if (CommandUx.startsQuoted(list)) {
      return List.of(list, list.substring(0, list.length() - 1) + ",");
    }
    return head.isEmpty() ? List.of(list) : List.of(list, list + ",");
  }
}
