package org.fetarute.fetaruteTCAddon.company.api;

import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteStopDirectives;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignTextParser;

/** 节点只读首段。停靠表里的动作由运行时的指令解析器定位，不能把节点中恰好同名的站码当成动作参数。 */
final class OperatorCodeReferences {
  private final String oldKey;
  private final String replacement;

  OperatorCodeReferences(Operator operator, String replacement) {
    this.oldKey = Operator.codeKey(operator.code());
    this.replacement = replacement;
  }

  boolean matches(String code) {
    return Operator.codeKey(code).equals(oldKey);
  }

  /** 与建牌使用相同节点语法。保留名称内的空格、原始分隔符、股道和序号的前导零。 */
  String node(String text) {
    int colon = text.indexOf(':');
    if (colon <= 0
        || !matches(text.substring(0, colon))
        || SignTextParser.parseWaypointLike(text, NodeType.WAYPOINT).isEmpty()) {
      return text;
    }
    String prefix = text.substring(0, colon);
    return text.substring(0, prefix.length() - prefix.stripLeading().length())
        + replacement
        + text.substring(prefix.stripTrailing().length());
  }

  /** SQL 允许整库登记，回库白名单只认单股道。两者都不改车站或五段咽喉。 */
  String inspectorDepot(String text, boolean wholeAllowed) {
    String[] parts = text.split(":", -1);
    if (parts.length < 3
        || !"D".equalsIgnoreCase(parts[1])
        || parts[2].isBlank()
        || !matches(parts[0])) {
      return text;
    }
    if (parts.length == 3 && wholeAllowed) {
      return replacement + text.substring(parts[0].length());
    }
    return parts.length == 4 ? node(text) : text;
  }

  String notes(String text) {
    return RouteStopDirectives.mapReferences(
        text, this::node, code -> matches(code) ? replacement : code);
  }
}
