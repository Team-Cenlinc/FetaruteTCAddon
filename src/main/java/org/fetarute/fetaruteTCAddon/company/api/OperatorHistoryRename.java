package org.fetarute.fetaruteTCAddon.company.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.company.model.Operator;

/** 根据唯一代码迁移岗位记录和旧印章。带公司前缀的印章仍须核对公司，避免改到已注销公司的历史记录。 */
record OperatorHistoryRename(Operator operator, String code) {
  String passport(String raw) {
    return mapStamps(raw, java.util.List.of("stations", "lines", "operators"), this::stamp);
  }

  /** 按指定种类迁移印章。线路改码不能误改同名车站或运营商。 */
  static String mapStamps(
      String raw, java.util.List<String> fields, java.util.function.UnaryOperator<String> mapper) {
    var root = JsonParser.parseString(raw).getAsJsonObject();
    boolean changed = false;
    for (String field : fields) {
      if (!root.has(field)) {
        continue;
      }
      Set<String> stamps = new LinkedHashSet<>();
      boolean rewrite = false;
      for (var stamp : root.getAsJsonArray(field)) {
        String key = stamp.getAsString();
        String replacement = mapper.apply(key);
        rewrite |= !replacement.equals(key);
        stamps.add(replacement);
      }
      if (rewrite) {
        JsonArray array = new JsonArray();
        stamps.forEach(array::add);
        root.add(field, array);
        changed = true;
      }
    }
    return changed ? root.toString() : raw;
  }

  private String stamp(String key) {
    int slash = key.indexOf('/');
    String raw = key.substring(slash + 1);
    int colon = raw.indexOf(':');
    String op = colon < 0 ? raw : raw.substring(0, colon);
    if (!Operator.codeKey(op).equals(Operator.codeKey(operator.code()))) {
      return key;
    }
    String suffix = raw.substring(op.length());
    if (slash >= 0 && !key.substring(0, slash).equalsIgnoreCase(operator.companyId().toString())) {
      return key;
    }
    return operator.companyId() + "/" + code.toUpperCase(Locale.ROOT) + suffix;
  }

  String crew(String raw) {
    var root = JsonParser.parseString(raw).getAsJsonObject();
    if (!root.has("operator")) {
      return raw;
    }
    if ((root.has("station") || root.has("parentZone") || root.has("zone"))
        && Operator.codeKey(root.get("operator").getAsString())
            .equals(Operator.codeKey(operator.code()))) {
      root.addProperty("operator", code);
      return root.toString();
    }
    return raw;
  }
}
