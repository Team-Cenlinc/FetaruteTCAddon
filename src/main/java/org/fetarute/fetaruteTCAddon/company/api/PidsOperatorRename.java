package org.fetarute.fetaruteTCAddon.company.api;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.display.pids.bulletin.PidsBulletin;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsScreen;

/** 将 PIDS 的车站、运营商、轮播及线路过滤作为一个整体迁移。公告另有公司 UUID，必须按发布公司隔离。 */
final class PidsOperatorRename {
  private final Operator operator;
  private final String oldCode;
  private final String newCode;
  private final Map<String, Set<UUID>> companies = new HashMap<>();

  PidsOperatorRename(Operator operator, String replacement, OperatorCodeIndex index) {
    this.operator = operator;
    this.oldCode = upper(operator.code());
    this.newCode = upper(replacement);
    for (var op : index.all()) {
      String code = upper(op.code());
      companies.computeIfAbsent(code, k -> new HashSet<>()).add(op.companyId());
    }
  }

  private static String upper(String value) {
    return value.trim().toUpperCase(Locale.ROOT);
  }

  /** 轮播、分场站台和带前缀的线路选择也能间接引用改码运营商。不能让 OWNER 通过这些引用修改另一家公司的屏。 */
  boolean involvesOtherCompany(Set<PidsScreen> screens) {
    return screens.stream()
        .flatMap(s -> operators(s).stream())
        .filter(code -> !code.equals(oldCode))
        .anyMatch(
            code -> !companies.getOrDefault(code, Set.of()).equals(Set.of(operator.companyId())));
  }

  private static Set<String> operators(PidsScreen screen) {
    var codes = new HashSet<>(screen.rotation());
    screen.operatorCode().ifPresent(codes::add);
    for (String line :
        java.util.stream.Stream.concat(screen.lines().stream(), screen.platforms().stream())
            .toList()) {
      int colon = line.indexOf(':');
      if (colon > 0) {
        codes.add(upper(line.substring(0, colon)));
      }
    }
    return codes;
  }

  Map<PidsScreen, PidsScreen> screens(List<PidsScreen> all, Set<String> conflicts) {
    Map<PidsScreen, PidsScreen> changes = new HashMap<>();
    for (var screen : all) {
      Set<String> codes = operators(screen);
      if (!codes.contains(oldCode)) {
        continue;
      }
      String label = "PIDS:" + screen.id();
      if (codes.contains(newCode)) {
        conflicts.add(label);
        continue;
      }
      changes.put(screen, screen.renameOperator(oldCode, newCode));
    }
    return changes;
  }

  /** 包含已结束和定时公告，原样保留公告文案、发布时间、筛选条件和发布人。 */
  Map<PidsBulletin, PidsBulletin> bulletins(List<PidsBulletin> all) {
    Map<PidsBulletin, PidsBulletin> changes = new HashMap<>();
    for (var bulletin : all) {
      if (!bulletin.companyId().equals(operator.companyId())
          || !bulletin.operatorCode().equals(oldCode)) {
        continue;
      }
      changes.put(bulletin, bulletin.withOperatorCode(newCode));
    }
    return changes;
  }
}
