package org.fetarute.fetaruteTCAddon.passport;

import java.util.Comparator;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.api.StationDirectory;

/** 印章使用「公司 UUID/原代码」去重。未归属的旧键原样保留，绝不采用目录中碰巧排第一的同码公司。 线路白名单、显示回退和排序仍取原代码，内部 UUID 不发给玩家。 */
enum PassportStamp {
  STATION,
  LINE,
  OPERATOR;

  private static final int UUID_LENGTH = 36;

  static final Comparator<String> ORDER =
      Comparator.comparing(PassportStamp::code).thenComparing(Comparator.naturalOrder());

  private static boolean scoped(String key) {
    return key.indexOf('/') == UUID_LENGTH;
  }

  /** 歧义旧章保留作展示。若已有同码的新章，旧章不能证明还去过另一家公司，不能额外增加成就进度。 */
  static int count(Set<String> keys) {
    if (keys.stream().allMatch(PassportStamp::scoped)) {
      return keys.size();
    }
    Set<String> overlaps = new HashSet<>();
    for (String key : keys) {
      if (scoped(key) && keys.contains(code(key))) {
        overlaps.add(code(key));
      }
    }
    return keys.size() - overlaps.size();
  }

  static String code(String key) {
    return scoped(key) ? key.substring(UUID_LENGTH + 1) : key;
  }

  static Optional<UUID> company(String key) {
    if (!scoped(key)) {
      return Optional.empty();
    }
    try {
      return Optional.of(UUID.fromString(key.substring(0, UUID_LENGTH)));
    } catch (IllegalArgumentException ex) {
      return Optional.empty();
    }
  }

  /** 显式绑定的车站能区分跨公司同码站，只有绑定与实际停靠节点一致时才使用它。 */
  static String boundStation(
      String raw, Optional<UUID> stationId, StationDirectory.Snapshot directory) {
    return stationId
        .flatMap(directory::station)
        .filter(entry -> raw.equalsIgnoreCase(entry.operator().code() + ":" + entry.code()))
        .map(entry -> entry.companyId() + "/" + raw)
        .orElse(raw);
  }

  /** 本运营商有明确的交路归属。直通其他运营商时按实际站码、线码查目录，不能沿用车辆所属公司。 */
  String collect(String raw, Passport.Leg leg, StationDirectory.Snapshot directory) {
    if (scoped(raw)) {
      return raw;
    }
    String operator = raw.split(":", 2)[0];
    return operator.equalsIgnoreCase(leg.routeOperator())
        ? leg.companyId() + "/" + raw
        : resolve(raw, directory);
  }

  /** 仅迁移原来没有公司信息的键。集合合并自动消除与同次新盖印章的重复。 */
  Set<String> migrate(Set<String> keys, StationDirectory.Snapshot directory) {
    if (keys.stream().allMatch(PassportStamp::scoped)) {
      return keys;
    }
    Set<String> result = new HashSet<>();
    for (String key : keys) {
      result.add(scoped(key) ? key : resolve(key, directory));
    }
    return result;
  }

  private String resolve(String raw, StationDirectory.Snapshot directory) {
    String[] parts = raw.split(":", 2);
    if (this != OPERATOR && parts.length != 2) {
      return raw;
    }
    var owner =
        switch (this) {
          case STATION -> directory
              .uniqueStation(Optional.empty(), parts[0], parts[1])
              .map(StationDirectory.StationEntry::companyId);
          case LINE -> directory
              .uniqueLine(Optional.empty(), parts[0], parts[1])
              .map(line -> line.operator().companyId());
          case OPERATOR -> directory.uniqueOperator(raw).map(op -> op.companyId());
        };
    return owner.map(id -> id + "/" + raw).orElse(raw);
  }
}
