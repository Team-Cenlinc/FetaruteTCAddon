package org.fetarute.fetaruteTCAddon.dispatcher.route;

import java.util.Locale;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;

/**
 * 停靠点备注（{@link RouteStop#notes()}）里动作指令的读取规则。
 *
 * <p>运行时执行（{@code RouteStopActionResolver}）与只读展示（公开 API、HUD、停靠线路）读同一条指令时都走这里， 两边不会对同一行备注给出不同的解析结果。
 */
public final class RouteStopDirectives {

  private static final Pattern ACTION_PREFIX_PATTERN =
      Pattern.compile(
          "^(CHANGE|DYNAMIC|ACTION|POWER|DECP|COPL|CRET|DSTY)\\b", Pattern.CASE_INSENSITIVE);

  private RouteStopDirectives() {}

  /** 补经过只认直接指定的无动作 PASS，未知备注也不能当成可略过的操作。节点类型由图或实体牌另行核对。 */
  public static boolean plainWaypointPass(RouteStop stop, NodeId node) {
    return stop.passType() == RouteStopPassType.PASS
        && stop.stationId().isEmpty()
        && stop.waypointNodeId().equals(Optional.of(node.value()))
        && stop.notes().orElse("").isBlank()
        && stop.dwellSeconds().orElse(0) == 0;
  }

  /**
   * 读取指定前缀的指令内容。
   *
   * <p>备注可有多行，取第一条前缀匹配（不区分大小写）且内容非空的指令；内容取前缀（及其后的冒号）之后、第一个空格之前的部分。 DYNAMIC 与选台、编表读同一段（{@link
   * DynamicStopMatcher#parseDynamicSpec(RouteStop)}）：可以跟在 CRET/DSTY/STOP 之后，选择器内的空白不截断。
   *
   * @param stop 停靠点
   * @param prefix 指令前缀，如 CHANGE/DYNAMIC/DSTY
   * @return 去掉前缀后的内容
   */
  public static Optional<String> target(RouteStop stop, String prefix) {
    if (stop == null || prefix == null || prefix.isBlank() || stop.notes().isEmpty()) {
      return Optional.empty();
    }
    if ("DYNAMIC".equalsIgnoreCase(prefix.trim())) {
      return DynamicStopMatcher.directiveTarget(stop);
    }
    String raw = stop.notes().orElse("");
    if (raw.isBlank()) {
      return Optional.empty();
    }
    String normalized = raw.replace("\r\n", "\n").replace('\r', '\n');
    for (String line : normalized.split("\n", -1)) {
      if (line == null) {
        continue;
      }
      String trimmed = line.trim();
      if (trimmed.isEmpty()) {
        continue;
      }
      if (!ACTION_PREFIX_PATTERN.matcher(trimmed).find()) {
        continue;
      }
      String normalizedAction = normalizeActionLine(trimmed);
      String actualPrefix = firstSegment(normalizedAction).trim();
      if (!actualPrefix.equalsIgnoreCase(prefix)) {
        continue;
      }
      String rest = normalizedAction.substring(actualPrefix.length()).trim();
      if (rest.startsWith(":")) {
        rest = rest.substring(1).trim();
      }
      if (rest.isBlank()) {
        continue;
      }
      int ws = rest.indexOf(' ');
      if (ws >= 0) {
        rest = rest.substring(0, ws).trim();
      }
      if (!rest.isBlank()) {
        return Optional.of(rest);
      }
    }
    return Optional.empty();
  }

  /** 逐行迁移动作的结构化引用。出入库节点和同行的动态选台分别处理，不重排指令，也不改行尾或说明文字。 换线只改限定线路的运营商段，其他动作中的普通字符串不作为节点处理。 */
  public static String mapReferences(
      String notes, UnaryOperator<String> node, UnaryOperator<String> operator) {
    return mapReferences(notes, node, operator, (op, line) -> line);
  }

  /** 按限定运营商改写换线的线路段，保留行尾说明、其他动作及原换行。 */
  public static String mapChangeLines(
      String notes, java.util.function.BiFunction<String, String, String> mapper) {
    return mapReferences(notes, UnaryOperator.identity(), UnaryOperator.identity(), mapper);
  }

  private static String mapReferences(
      String notes,
      UnaryOperator<String> node,
      UnaryOperator<String> operator,
      java.util.function.BiFunction<String, String, String> mapper) {
    StringBuilder out = new StringBuilder(notes.length());
    int start = 0;
    for (int i = 0; i <= notes.length(); i++) {
      if (i < notes.length() && notes.charAt(i) != '\r' && notes.charAt(i) != '\n') {
        continue;
      }
      String line = notes.substring(start, i);
      String body = line.stripLeading();
      out.append(line, 0, line.length() - body.length());
      out.append(
          DynamicStopMatcher.mapOperators(mapTarget(body, node, operator, mapper), operator));
      if (i < notes.length()) {
        out.append(notes.charAt(i));
      }
      start = i + 1;
    }
    return out.toString();
  }

  private static String mapTarget(
      String line,
      UnaryOperator<String> node,
      UnaryOperator<String> operator,
      java.util.function.BiFunction<String, String, String> mapper) {
    Matcher action = ACTION_PREFIX_PATTERN.matcher(line);
    if (!action.find()) {
      return line;
    }
    String keyword = action.group(1).toUpperCase(Locale.ROOT);
    if (!keyword.equals("CHANGE") && !keyword.equals("CRET") && !keyword.equals("DSTY")) {
      return line;
    }
    String target = line.substring(action.end()).stripLeading();
    if (target.startsWith(":")) {
      target = target.substring(1).stripLeading();
    }
    int start = line.length() - target.length();
    String value = firstSegment(target);
    if (value.isEmpty()
        || value.length() == target.length()
        || target.charAt(value.length()) != ':') {
      return line;
    }
    if (keyword.equals("CHANGE")) {
      String suffix = target.substring(value.length() + 1);
      int end = 0;
      while (end < suffix.length() && !Character.isWhitespace(suffix.charAt(end))) {
        end++;
      }
      return line.substring(0, start)
          + operator.apply(value)
          + ":"
          + mapper.apply(value, suffix.substring(0, end))
          + suffix.substring(end);
    }
    if (value.equalsIgnoreCase("DYNAMIC")) {
      return line;
    }
    int end = 0;
    while (end < target.length() && !Character.isWhitespace(target.charAt(end))) {
      end++;
    }
    return line.substring(0, start) + node.apply(target.substring(0, end)) + target.substring(end);
  }

  /**
   * 停靠点备注里有没有除 {@code DYNAMIC} 以外的动作指令（换线、加挂、拆开、换模、折返、销毁等）：有的话这一站的作业离不开停车。
   *
   * @param stop 停靠点
   */
  public static boolean hasAction(RouteStop stop) {
    if (stop == null || stop.notes().isEmpty()) {
      return false;
    }
    String normalized = stop.notes().get().replace("\r\n", "\n").replace('\r', '\n');
    for (String line : normalized.split("\n", -1)) {
      String trimmed = line == null ? "" : line.trim();
      if (trimmed.isEmpty() || !ACTION_PREFIX_PATTERN.matcher(trimmed).find()) {
        continue;
      }
      String prefix = firstSegment(normalizeActionLine(trimmed)).trim();
      if (!"DYNAMIC".equalsIgnoreCase(prefix)) {
        return true;
      }
    }
    return false;
  }

  private static String firstSegment(String line) {
    if (line == null || line.isEmpty()) {
      return "";
    }
    int idx = 0;
    while (idx < line.length()) {
      char ch = line.charAt(idx);
      if (Character.isWhitespace(ch) || ch == ':') {
        break;
      }
      idx++;
    }
    return line.substring(0, idx);
  }

  private static String normalizeActionLine(String line) {
    String trimmed = line.trim();
    Matcher matcher = ACTION_PREFIX_PATTERN.matcher(trimmed);
    if (!matcher.find()) {
      return trimmed;
    }
    String prefix = matcher.group(1).toUpperCase(Locale.ROOT);
    String rest = trimmed.substring(prefix.length()).trim();
    if (rest.isEmpty()) {
      return prefix;
    }
    if (rest.startsWith(":")) {
      rest = rest.substring(1).trim();
    }
    if ("CRET".equals(prefix) || "DSTY".equals(prefix)) {
      return rest.isEmpty() ? prefix : prefix + " " + rest;
    }
    return prefix + ":" + rest;
  }
}
