package org.fetarute.fetaruteTCAddon.company.model;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Route 实体，描述线路运行形态。 */
public record Route(
    UUID id,
    String code,
    UUID lineId,
    String name,
    Optional<String> secondaryName,
    RoutePatternType patternType,
    RouteOperationType operationType,
    Optional<Integer> distanceMeters,
    Optional<Integer> runtimeSeconds,
    Map<String, Object> metadata,
    Instant createdAt,
    Instant updatedAt) {
  /** 一次性交路的编号与加开单共用 UUID，只有编号和来源标记同时匹配才允许自动回收。 */
  public static String bookCode(UUID id) {
    return "XB" + id.toString().replace("-", "").toUpperCase(java.util.Locale.ROOT);
  }

  /** 临时交路仅继承这条原交路的选车与动力参照，实际停站由独立快照提供。 */
  public Optional<UUID> bookSource() {
    return bookSource(id, code, metadata);
  }

  /** 目录投影无需加载停靠表和完整交路实体，也按与运行时相同的规则排除一次性交路。 */
  public static Optional<UUID> bookSource(UUID id, String code, Map<String, Object> metadata) {
    if (!(metadata.get("extra_book_source") instanceof String source)
        || !code.equals(bookCode(id))) {
      return Optional.empty();
    }
    try {
      return Optional.of(UUID.fromString(source)).filter(base -> !base.equals(id));
    } catch (IllegalArgumentException invalid) {
      return Optional.empty();
    }
  }

  public Route {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(code, "code");
    Objects.requireNonNull(lineId, "lineId");
    Objects.requireNonNull(name, "name");
    secondaryName = secondaryName == null ? Optional.empty() : secondaryName;
    Objects.requireNonNull(patternType, "patternType");
    Objects.requireNonNull(operationType, "operationType");
    distanceMeters = distanceMeters == null ? Optional.empty() : distanceMeters;
    runtimeSeconds = runtimeSeconds == null ? Optional.empty() : runtimeSeconds;
    metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    Objects.requireNonNull(createdAt, "createdAt");
    Objects.requireNonNull(updatedAt, "updatedAt");
  }
}
