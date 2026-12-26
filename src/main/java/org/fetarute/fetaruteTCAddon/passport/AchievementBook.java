package org.fetarute.fetaruteTCAddon.passport;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.bukkit.configuration.ConfigurationSection;
import org.fetarute.fetaruteTCAddon.company.api.StationDirectory;
import org.fetarute.fetaruteTCAddon.company.model.RoutePatternType;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistKey;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistPlanService;

/** 一次重载产生一份不可变的成就规则，后台结算不读取 Bukkit 配置。 */
public record AchievementBook(
    List<Rule> rules,
    Map<String, String> families,
    Optional<ConsistPlanService> plans,
    StationDirectory.Snapshot directory) {
  static final int VERSION = 6;

  /** 仅替换旧版内置的岗位门槛、说明和称号。保留自定义条件、显示开关与永久解锁 ID。 */
  static void migrateRoles(ConfigurationSection entries, ConfigurationSection defaults) {
    var generalist = entries.getConfigurationSection("all-roles");
    if (generalist != null
        && "CAREER_ROLES".equals(generalist.getString("condition.type"))
        && Integer.valueOf(4).equals(generalist.get("condition.target"))
        && ("司机、车掌、信号员和站长各完成至少一次有效作业".equals(generalist.getString("description"))
            || "在任意四个岗位各完成至少一次有效作业".equals(generalist.getString("description")))) {
      generalist.set("condition.target", defaults.get("all-roles.condition.target"));
      generalist.set("description", defaults.get("all-roles.description"));
    }
    if ("全岗通".equals(entries.getString("five-roles.name"))
        && "CAREER_ROLES".equals(entries.getString("five-roles.condition.type"))
        && Integer.valueOf(5).equals(entries.get("five-roles.condition.target"))) {
      entries.set("five-roles.name", defaults.get("five-roles.name"));
    }
  }

  private static final StationDirectory.Snapshot NO_DIRECTORY = StationDirectory.detachedSnapshot();

  public AchievementBook(List<Rule> rules, Map<String, String> families) {
    this(rules, families, Optional.empty(), NO_DIRECTORY);
  }

  /** 捕获同一轮结算与渲染使用的主数据，避免在数据库事务内重新查询目录。 */
  AchievementBook withCatalog(
      Optional<ConsistPlanService> service, StationDirectory.Snapshot snapshot) {
    return new AchievementBook(rules, families, service, snapshot);
  }

  public AchievementBook {
    rules = List.copyOf(rules);
    families = Map.copyOf(families);
  }

  /** 公开名称与未命名编组使用不同的键空间。公开名称跨公司归并，未命名车仅按本公司编组或指定车系归并。 */
  Map<String, Passport.Vehicle> group(Map<String, Passport.Vehicle> variants) {
    Map<String, Passport.Vehicle> models = new HashMap<>();
    for (var vehicle : variants.values()) {
      String family = families.getOrDefault(vehicle.pattern(), vehicle.pattern());
      var representative = new Passport.Vehicle(vehicle.rides(), vehicle.companyId(), family);
      String key =
          plans
              .flatMap(s -> s.passengerName(vehicle.companyId(), family))
              .flatMap(ConsistKey::of)
              .map(AchievementBook::modelKey)
              .orElseGet(() -> "variant:" + representative.variantKey());
      models.merge(key, representative, Passport.Vehicle::combine);
    }
    return models;
  }

  /** 按公开名称筛选的成就只读取具名车型，不匹配未命名车的内部编组键。 */
  private static String modelKey(String name) {
    return "name:" + name;
  }

  enum Metric {
    RIDES,
    STOPS,
    METERS,
    SECONDS,
    LONGEST,
    UNIQUE_STATIONS,
    UNIQUE_LINES,
    UNIQUE_PATTERNS,
    UNIQUE_OPERATORS,
    UNIQUE_MODELS,
    UNIQUE_VARIANTS,
    DRIVER_TRIPS,
    DRIVER_S,
    GUARD_TRIPS,
    GUARD_S,
    SIGNALLER_TRAINS,
    SIGNALLER_PRE_ROUTED,
    STATION_MASTER_SIGNALS,
    STATION_MASTER_WATCHES,
    INSPECTOR_TRAINS,
    INSPECTOR_QUIZ_RIGHT,
    CAREER_ROLES;

    boolean career() {
      return switch (this) {
        case DRIVER_TRIPS,
            DRIVER_S,
            GUARD_TRIPS,
            GUARD_S,
            SIGNALLER_TRAINS,
            SIGNALLER_PRE_ROUTED,
            STATION_MASTER_SIGNALS,
            STATION_MASTER_WATCHES,
            INSPECTOR_TRAINS,
            INSPECTOR_QUIZ_RIGHT,
            CAREER_ROLES -> true;
        default -> false;
      };
    }
  }

  /** ID 是永久解锁凭据；名称、描述、目标值可以调整。 */
  public record Rule(
      String id,
      String name,
      String description,
      boolean hidden,
      Metric metric,
      long target,
      Optional<String> model,
      Optional<String> variant,
      Optional<RoutePatternType> pattern,
      Set<String> lines) {
    public Rule {
      lines = Set.copyOf(lines);
    }

    long progress(Passport p) {
      return switch (metric) {
        case RIDES -> {
          if (pattern.isPresent()) {
            yield p.patterns().getOrDefault(pattern.get(), 0L);
          }
          if (model.isPresent()) {
            var vehicle = p.models().get(modelKey(model.get()));
            yield vehicle == null ? 0L : vehicle.rides();
          }
          if (variant.isPresent()) {
            // 配置中的 variant 未限定公司，累计各公司同一编组的乘次。
            yield p.variants().values().stream()
                .filter(v -> v.pattern().equals(variant.get()))
                .mapToLong(Passport.Vehicle::rides)
                .sum();
          }
          yield p.rides();
        }
        case STOPS -> p.stops();
        case METERS -> p.meters();
        case SECONDS -> p.seconds();
        case LONGEST -> p.longest();
        case UNIQUE_STATIONS -> PassportStamp.count(p.stations());
        case UNIQUE_LINES -> lines.isEmpty()
            ? PassportStamp.count(p.lines())
            : p.lines().stream()
                .map(PassportStamp::code)
                .filter(lines::contains)
                .distinct()
                .count();
        case UNIQUE_PATTERNS -> p.patterns().size();
        case UNIQUE_OPERATORS -> PassportStamp.count(p.operators());
        case UNIQUE_MODELS -> p.models().size();
        case UNIQUE_VARIANTS -> p.variants().size();
        case DRIVER_TRIPS -> p.career().driverTrips();
        case DRIVER_S -> p.career().driverS();
        case GUARD_TRIPS -> p.career().guardTrips();
        case GUARD_S -> p.career().guardS();
        case SIGNALLER_TRAINS -> p.career().signallerTrains();
        case SIGNALLER_PRE_ROUTED -> p.career().preRouted();
        case STATION_MASTER_SIGNALS -> p.career().stationSignals();
        case STATION_MASTER_WATCHES -> p.career().departureWatches();
        case INSPECTOR_TRAINS -> p.career().inspectedTrains();
        case INSPECTOR_QUIZ_RIGHT -> p.career().inspectorQuizRight();
        case CAREER_ROLES -> p.career().roles();
      };
    }
  }

  /** 整份校验成功才替换旧规则。Bukkit 的 getter 会转换部分标量或静默使用默认值，先验证原始类型和层级。 */
  static AchievementBook parse(ConfigurationSection config) {
    checkKeys(config, Set.of("config-version", "families", "achievements"));
    if (!config.isInt("config-version") || config.getInt("config-version") != VERSION) {
      throw new IllegalArgumentException("不支持的成就配置版本");
    }
    Map<String, String> families = new HashMap<>();
    if (config.contains("families")) {
      var group = section(config, "families");
      for (String family : group.getKeys(false)) {
        String key = ConsistKey.of(family).orElseThrow();
        if (!(group.get(family) instanceof List<?> members)) {
          throw new IllegalArgumentException("车系成员必须是列表：" + family);
        }
        for (var member : members) {
          if (!(member instanceof String variant)
              || variant.isBlank()
              || families.putIfAbsent(ConsistKey.of(variant).orElseThrow(), key) != null) {
            throw new IllegalArgumentException("涂装无效或归属重复：" + member);
          }
        }
      }
    }
    List<Rule> rules = new ArrayList<>();
    var entries = section(config, "achievements");
    for (String id : entries.getKeys(false)) {
      var entry = section(entries, id);
      checkKeys(entry, Set.of("name", "description", "hidden", "enabled", "condition"));
      for (String flag : List.of("enabled", "hidden")) {
        if (entry.contains(flag) && !entry.isBoolean(flag)) {
          throw new IllegalArgumentException(id + "." + flag + " 必须是布尔值");
        }
      }
      if (entry.getBoolean("enabled", true)) {
        rules.add(parseRule(id, entry));
      }
    }
    return new AchievementBook(rules, families);
  }

  private static Rule parseRule(String id, ConfigurationSection entry) {
    var condition = section(entry, "condition");
    checkKeys(
        condition, Set.of("type", "target", "train-model", "variant", "lines", "service-pattern"));
    if (!condition.isInt("target") && !condition.isLong("target")) {
      throw new IllegalArgumentException("成就目标必须是整数：" + id);
    }
    Metric metric = Metric.valueOf(text(condition, "type").toUpperCase(Locale.ROOT));
    long target = condition.getLong("target");
    Optional<String> model = filter(condition, "train-model");
    Optional<String> variant = filter(condition, "variant");
    Optional<RoutePatternType> pattern =
        condition.contains("service-pattern")
            ? Optional.of(
                RoutePatternType.fromToken(text(condition, "service-pattern"))
                    .orElseThrow(() -> new IllegalArgumentException("未知车种：" + id)))
            : Optional.empty();
    long rideFilters =
        java.util.stream.Stream.of(model, variant, pattern).filter(Optional::isPresent).count();
    Set<String> lines = lineFilter(condition);
    String name = text(entry, "name").trim();
    if (name.isEmpty()
        || target <= 0
        || (!lines.isEmpty() && (metric != Metric.UNIQUE_LINES || target > lines.size()))
        || (metric == Metric.CAREER_ROLES && target > CareerProgress.ROLE_COUNT)
        || (metric == Metric.UNIQUE_PATTERNS && target > RoutePatternType.values().length)
        || rideFilters > (metric == Metric.RIDES ? 1 : 0)) {
      throw new IllegalArgumentException("成就条件无效：" + id);
    }
    return new Rule(
        id,
        name,
        entry.contains("description") ? text(entry, "description") : "",
        entry.getBoolean("hidden"),
        metric,
        target,
        model,
        variant,
        pattern,
        lines);
  }

  /** 线路图鉴以运营商和线路代码共同识别一条线；不写名单表示任意线路，显式空名单视为配置错误。 */
  private static Set<String> lineFilter(ConfigurationSection condition) {
    if (!condition.contains("lines")) {
      return Set.of();
    }
    if (!(condition.get("lines") instanceof List<?> values) || values.isEmpty()) {
      throw new IllegalArgumentException("lines 必须是非空线路列表：" + condition.getCurrentPath());
    }
    Set<String> lines = new HashSet<>();
    for (Object value : values) {
      if (!(value instanceof String key)) {
        throw new IllegalArgumentException("线路必须是文本：" + value);
      }
      String[] parts = key.split(":", -1);
      if (parts.length != 2
          || parts[0].isBlank()
          || parts[1].isBlank()
          || !lines.add((parts[0].strip() + ":" + parts[1].strip()).toUpperCase(Locale.ROOT))) {
        throw new IllegalArgumentException("线路应为不重复的 运营商:线路 代码：" + key);
      }
    }
    return Set.copyOf(lines);
  }

  private static Optional<String> filter(ConfigurationSection condition, String key) {
    if (!condition.contains(key)) {
      return Optional.empty();
    }
    String value = text(condition, key);
    if (value.isBlank()) {
      throw new IllegalArgumentException("筛选条件不能为空：" + condition.getCurrentPath() + "." + key);
    }
    return ConsistKey.of(value);
  }

  private static void checkKeys(ConfigurationSection parent, Set<String> allowed) {
    for (String key : parent.getKeys(false)) {
      if (!allowed.contains(key)) {
        throw new IllegalArgumentException("未知或层级错误的字段：" + parent.getCurrentPath() + "." + key);
      }
    }
  }

  private static ConfigurationSection section(ConfigurationSection parent, String key) {
    if (parent.get(key) instanceof ConfigurationSection value) {
      return value;
    }
    throw new IllegalArgumentException("缺少配置段或类型错误：" + parent.getCurrentPath() + "." + key);
  }

  private static String text(ConfigurationSection parent, String key) {
    if (parent.get(key) instanceof String value) {
      return value;
    }
    throw new IllegalArgumentException("必须是文本：" + parent.getCurrentPath() + "." + key);
  }
}
