package org.fetarute.fetaruteTCAddon.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.incendo.cloud.context.CommandInput;
import org.incendo.cloud.suggestion.SuggestionProvider;

/**
 * 命令补全工具：提供可复用的 SuggestionProvider 构造方法。
 *
 * <p>命令层的补全逻辑应尽量保持“纯函数”：给定输入前缀，返回占位符 + 候选值，避免在这里引入数据库副作用。
 */
public final class CommandSuggestionProviders {

  private CommandSuggestionProviders() {}

  /** 在筛选完原值后再按客户端输入方式引用候选。同一批只检查一次输入是否已经起了双引号。 */
  static java.util.function.UnaryOperator<String> quoteSuggestions(CommandInput input) {
    boolean quoted = input != null && CommandUx.startsQuoted(input.lastRemainingToken());
    return value -> CommandUx.suggestion(value, quoted);
  }

  /** 图、ETA、占用和区间限速共用节点候选。对原值匹配和排序，只转义最终要发给客户端的节点。 */
  static List<String> nodeIds(RailGraph graph, String token, int limit) {
    String prefix = CommandUx.suggestionPrefix(token);
    boolean quoted = CommandUx.startsQuoted(token);
    return graph.nodes().stream()
        .filter(node -> node != null && node.id() != null)
        .map(RailNode::id)
        .map(id -> id.value())
        .filter(value -> value != null && value.regionMatches(true, 0, prefix, 0, prefix.length()))
        .distinct()
        .sorted()
        .limit(limit)
        .map(id -> CommandUx.suggestion(id, quoted))
        .toList();
  }

  /** 返回一个只输出占位符的补全提供者（用于 flag value 或自由输入参数）。 */
  public static <C> SuggestionProvider<C> placeholder(String placeholder) {
    return SuggestionProvider.suggestingStrings(placeholder);
  }

  /**
   * 枚举值补全：同时返回占位符与真实枚举候选（支持前缀过滤）。
   *
   * <p>用于 flag value 补全（如 --status / --service / --pattern），避免玩家不知道要填什么字符串。
   *
   * @param enumClass 枚举类型
   * @param placeholder 空输入时输出的占位符（如 {@code <status>}）
   */
  public static <C, E extends Enum<E>> SuggestionProvider<C> enumValues(
      Class<E> enumClass, String placeholder) {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String prefix = normalizeUpperPrefix(input);
          List<String> suggestions = new ArrayList<>();
          if (prefix.isBlank()) {
            suggestions.add(placeholder);
          }
          E[] values = enumClass.getEnumConstants();
          if (values == null) {
            return suggestions;
          }
          for (E value : values) {
            String name = value.name();
            if (prefix.isBlank() || name.startsWith(prefix)) {
              suggestions.add(name);
            }
          }
          return suggestions;
        });
  }

  /**
   * 枚举值补全（逗号分隔列表）：仅对最后一段做前缀匹配，并保留已输入的前缀。
   *
   * <p>例如：{@code OWNER,MAN} 会提示 {@code OWNER,MANAGER}。
   */
  public static <C, E extends Enum<E>> SuggestionProvider<C> enumValuesList(
      Class<E> enumClass, String placeholder) {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String rawPrefix = input == null ? "" : input.lastRemainingToken();
          String base = "";
          int idx = rawPrefix.lastIndexOf(',');
          if (idx >= 0) {
            base = rawPrefix.substring(0, idx + 1);
            rawPrefix = rawPrefix.substring(idx + 1);
          }
          String prefix = rawPrefix.trim().toUpperCase(Locale.ROOT);
          String spacer = rawPrefix.startsWith(" ") ? " " : "";
          List<String> suggestions = new ArrayList<>();
          if (prefix.isBlank()) {
            suggestions.add(placeholder);
          }
          E[] values = enumClass.getEnumConstants();
          if (values == null) {
            return suggestions;
          }
          for (E value : values) {
            String name = value.name();
            if (prefix.isBlank() || name.startsWith(prefix)) {
              suggestions.add(base + spacer + name);
            }
          }
          return suggestions;
        });
  }

  /** 将 Cloud 的输入 token 规范化为大写前缀，用于枚举类前缀过滤。 */
  private static String normalizeUpperPrefix(CommandInput input) {
    if (input == null) {
      return "";
    }
    return input.lastRemainingToken().trim().toUpperCase(Locale.ROOT);
  }
}
