package org.fetarute.fetaruteTCAddon.passport;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.api.StationDirectory;
import org.fetarute.fetaruteTCAddon.company.model.RoutePatternType;

/** 个人旅行护照。仅保存累计量与图鉴，不保留逐次行程或乘车时间线。 车种、车型及涂装按乘次统计，编组未知时仍可记录车种；里程不完整的区间单独计数。 */
public record Passport(
    long rides,
    long stops,
    long meters,
    long missingDistances,
    long seconds,
    long longest,
    Set<String> stations,
    Set<String> lines,
    Set<String> operators,
    Map<RoutePatternType, Long> patterns,
    Map<String, Vehicle> models,
    Map<String, Vehicle> variants,
    Set<String> unlocked,
    CareerProgress career,
    Map<String, RideCursor> cursors) {
  public Passport {
    cursors = cursors == null ? Map.of() : Map.copyOf(cursors);
    stations = Set.copyOf(stations);
    lines = Set.copyOf(lines);
    operators = Set.copyOf(operators);
    // 旧快照无法从车型或线路反推当次列车的停站模式。
    patterns = patterns == null ? Map.of() : Map.copyOf(patterns);
    models = Map.copyOf(models);
    variants = indexVariants(variants);
    unlocked = Set.copyOf(unlocked);
    // 首版旅行护照没有职业字段，反序列化旧快照时从零开始补算。
    career = java.util.Objects.requireNonNullElse(career, CareerProgress.EMPTY);
  }

  public static Passport empty() {
    return new Passport(
        0,
        0,
        0,
        0,
        0,
        0,
        Set.of(),
        Set.of(),
        Set.of(),
        Map.of(),
        Map.of(),
        Map.of(),
        Set.of(),
        CareerProgress.EMPTY,
        Map.of());
  }

  /** 旧护照只以编组键索引，能恢复的归属以条目中保存的公司为准。再次读取新快照不重复合并。 */
  private static Map<String, Vehicle> indexVariants(Map<String, Vehicle> source) {
    if (source.entrySet().stream().allMatch(e -> e.getKey().equals(e.getValue().variantKey()))) {
      return Map.copyOf(source);
    }
    Map<String, Vehicle> indexed = new HashMap<>();
    for (Vehicle vehicle : source.values()) {
      indexed.merge(vehicle.variantKey(), vehicle, Vehicle::combine);
    }
    return Map.copyOf(indexed);
  }

  /** 原始编组按公司分别记账；同名车型合并时只需保留一个可用于查询显示名的代表编组。 */
  public record Vehicle(long rides, UUID companyId, String pattern) {
    String variantKey() {
      return companyId + ":" + pattern;
    }

    static Vehicle combine(Vehicle previous, Vehicle next) {
      return new Vehicle(previous.rides() + next.rides(), next.companyId(), next.pattern());
    }
  }

  /** 每服仅保留最近一次成功入账的旅程、到站下标和站数。与累计值一同提交，重试不会重复累计。 */
  public record RideCursor(UUID rideId, int arrivalIndex, long stops) {}

  /** 一名乘客完成的一个区间。同次乘车的到站下标严格递增，越站造成的下标跳跃仍只记一站。 */
  public record Leg(
      String origin,
      String destination,
      String routeOperator,
      String line,
      RoutePatternType patternType,
      UUID companyId,
      Optional<String> variant,
      String server,
      UUID rideId,
      int arrivalIndex,
      long seconds,
      OptionalLong meters) {}

  /** 已有进度也要重新判定，使新增规则能够追溯解锁。 */
  public Passport update(Optional<Leg> leg, AchievementBook book) {
    return update(leg, book, career);
  }

  /** 在同一份进度上判定旅行与职业成就，避免两次写入覆盖彼此。 */
  public Passport update(Optional<Leg> leg, AchievementBook book, CareerProgress progress) {
    var directory = book.directory();
    Passport data = leg.map(segment -> recordLeg(segment, directory)).orElse(this);
    Passport current =
        new Passport(
            data.rides,
            data.stops,
            data.meters,
            data.missingDistances,
            data.seconds,
            data.longest,
            PassportStamp.STATION.migrate(data.stations, directory),
            PassportStamp.LINE.migrate(data.lines, directory),
            PassportStamp.OPERATOR.migrate(data.operators, directory),
            data.patterns,
            book.group(data.variants),
            data.variants,
            unlocked,
            progress,
            data.cursors);
    Set<String> earned = new HashSet<>(unlocked);
    for (var rule : book.rules()) {
      if (rule.progress(current) >= rule.target()) {
        earned.add(rule.id());
      }
    }
    if (earned.equals(unlocked)) {
      return current;
    }
    return new Passport(
        current.rides,
        current.stops,
        current.meters,
        current.missingDistances,
        current.seconds,
        current.longest,
        current.stations,
        current.lines,
        current.operators,
        current.patterns,
        current.models,
        current.variants,
        earned,
        progress,
        current.cursors);
  }

  private Passport recordLeg(Leg leg, StationDirectory.Snapshot directory) {
    RideCursor previous = cursors.get(leg.server());
    boolean first = previous == null || !previous.rideId().equals(leg.rideId());
    if (!first && leg.arrivalIndex() <= previous.arrivalIndex()) {
      return this;
    }
    long consecutive = first ? 1 : previous.stops() + 1;
    var nextCursors = new HashMap<>(cursors);
    nextCursors.put(leg.server(), new RideCursor(leg.rideId(), leg.arrivalIndex(), consecutive));

    Map<String, Vehicle> paints = new HashMap<>(variants);
    var services = new HashMap<>(patterns);
    if (first) {
      services.merge(leg.patternType(), 1L, Long::sum);
      leg.variant()
          .ifPresent(
              v -> {
                var visit = new Vehicle(1, leg.companyId(), v);
                paints.merge(visit.variantKey(), visit, Vehicle::combine);
              });
    }
    String line = PassportStamp.LINE.collect(leg.line(), leg, directory);
    String operator = line.split(":", 2)[0];
    return new Passport(
        rides + (first ? 1 : 0),
        stops + 1,
        meters + leg.meters().orElse(0),
        missingDistances + (leg.meters().isEmpty() ? 1 : 0),
        seconds + leg.seconds(),
        Math.max(longest, consecutive),
        plus(
            stations,
            PassportStamp.STATION.collect(leg.origin(), leg, directory),
            PassportStamp.STATION.collect(leg.destination(), leg, directory)),
        plus(lines, line),
        plus(operators, operator),
        services,
        Map.of(),
        paints,
        unlocked,
        career,
        nextCursors);
  }

  private static Set<String> plus(Set<String> source, String... keys) {
    var result = new HashSet<>(source);
    Collections.addAll(result, keys);
    return result;
  }
}
