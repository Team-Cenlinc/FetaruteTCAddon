package org.fetarute.fetaruteTCAddon.passport;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.bukkit.configuration.ConfigurationSection;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistKey;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistPlanService;

/** 一次重载产生一份不可变的成就规则，后台结算不读取 Bukkit 配置。 */
public record AchievementBook(
    List<Rule> rules, Map<String, String> families, Optional<ConsistPlanService> plans) {
  static final int VERSION = 2;

  public AchievementBook(List<Rule> rules, Map<String, String> families) {
    this(rules, families, Optional.empty());
  }

  AchievementBook withPlans(Optional<ConsistPlanService> service) {
    return new AchievementBook(rules, families, service);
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
      Optional<String> variant) {
    long progress(Passport p) {
      return switch (metric) {
        case RIDES -> {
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
        case UNIQUE_STATIONS -> p.stations().size();
        case UNIQUE_LINES -> p.lines().size();
        case UNIQUE_OPERATORS -> p.operators().size();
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
        case CAREER_ROLES -> p.career().roles();
      };
    }
  }

  /** 整份校验成功才替换旧规则，防止拼写错误导致无条件授予成就。 */
  static AchievementBook parse(ConfigurationSection config) {
    if (config.getInt("config-version") != VERSION) {
      throw new IllegalArgumentException("不支持的成就配置版本");
    }
    Map<String, String> families = new HashMap<>();
    ConfigurationSection group = config.getConfigurationSection("families");
    if (group != null) {
      for (String family : group.getKeys(false)) {
        String key = ConsistKey.of(family).orElseThrow();
        for (String variant : group.getStringList(family)) {
          if (families.putIfAbsent(ConsistKey.of(variant).orElseThrow(), key) != null) {
            throw new IllegalArgumentException("涂装归属重复：" + variant);
          }
        }
      }
    }
    List<Rule> rules = new ArrayList<>();
    var entries =
        Objects.requireNonNull(config.getConfigurationSection("achievements"), "缺少 achievements");
    for (String id : entries.getKeys(false)) {
      var entry = Objects.requireNonNull(entries.getConfigurationSection(id), id);
      if (!entry.getBoolean("enabled", true)) {
        continue;
      }
      var condition = Objects.requireNonNull(entry.getConfigurationSection("condition"), id);
      Metric metric =
          Metric.valueOf(
              Objects.requireNonNull(condition.getString("type"), id).toUpperCase(Locale.ROOT));
      if (!java.util.Set.of("type", "target", "train-model", "variant")
              .containsAll(condition.getKeys(false))
          || (!condition.isInt("target") && !condition.isLong("target"))) {
        throw new IllegalArgumentException("不支持的成就条件：" + id);
      }
      long target = condition.getLong("target");
      Optional<String> model = ConsistKey.of(condition.getString("train-model"));
      Optional<String> variant = ConsistKey.of(condition.getString("variant"));
      String name = Objects.requireNonNull(entry.getString("name"), id).trim();
      if (name.isEmpty()
          || target <= 0
          || (metric == Metric.CAREER_ROLES && target > 4)
          || (model.isPresent() && variant.isPresent())
          || (metric != Metric.RIDES && (model.isPresent() || variant.isPresent()))
          || condition.contains("train-model") != model.isPresent()
          || condition.contains("variant") != variant.isPresent()) {
        throw new IllegalArgumentException("成就条件无效：" + id);
      }
      rules.add(
          new Rule(
              id,
              name,
              Objects.requireNonNullElse(entry.getString("description"), ""),
              entry.getBoolean("hidden"),
              metric,
              target,
              model,
              variant));
    }
    return new AchievementBook(rules, families);
  }
}
