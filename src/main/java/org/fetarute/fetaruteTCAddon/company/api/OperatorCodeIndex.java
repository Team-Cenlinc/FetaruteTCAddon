package org.fetarute.fetaruteTCAddon.company.api;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.model.Company;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/** 旧库可能有多个公司使用同一运营商代码。按 UUID 保留全部实体，裸代码索引只收录唯一归属。 */
public record OperatorCodeIndex(
    List<Operator> all, Map<String, Operator> unique, Set<String> ambiguous) {
  public OperatorCodeIndex {
    all = List.copyOf(all);
    unique = Map.copyOf(unique);
    ambiguous = Set.copyOf(ambiguous);
  }

  /** 在一次目录重载内判定歧义，不依赖公司遍历顺序，也不为每条线路反复查库。 */
  public static OperatorCodeIndex load(StorageProvider provider) {
    Map<UUID, Operator> all = new LinkedHashMap<>();
    Map<String, Operator> unique = new HashMap<>();
    Set<String> ambiguous = new HashSet<>();
    for (Company company : provider.companies().listAll()) {
      if (company == null) {
        continue;
      }
      for (Operator operator : provider.operators().listByCompany(company.id())) {
        if (operator == null || all.putIfAbsent(operator.id(), operator) != null) {
          continue;
        }
        String key = Operator.codeKey(operator.code());
        if (!key.isBlank() && unique.putIfAbsent(key, operator) != null) {
          ambiguous.add(key);
        }
      }
    }
    unique.keySet().removeAll(ambiguous);
    return new OperatorCodeIndex(List.copyOf(all.values()), unique, ambiguous);
  }
}
