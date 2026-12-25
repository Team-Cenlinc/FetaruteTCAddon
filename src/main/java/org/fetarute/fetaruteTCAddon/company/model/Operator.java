package org.fetarute.fetaruteTCAddon.company.model;

import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** 运营商的代码是全服共享的牌子与直通交路标识。主次名称仅用于展示。 */
public record Operator(
    UUID id,
    String code,
    UUID companyId,
    String name,
    Optional<String> secondaryName,
    Optional<String> colorTheme,
    int priority,
    Optional<String> description,
    Map<String, Object> metadata,
    Instant createdAt,
    Instant updatedAt) {
  private static final Pattern CODE = Pattern.compile("[A-Za-z0-9_-]{1,64}");
  private static final Set<String> RESERVED = Set.of("auto", "portal", "switcher", "dynamic");

  /** 新代码只使用 ASCII，避开自动节点及动态选台指令的命名空间。展示名不受限制。 */
  public static boolean validCode(String code) {
    return code != null && CODE.matcher(code).matches() && !reservedCode(code);
  }

  public static boolean reservedCode(String code) {
    return RESERVED.contains(codeKey(code));
  }

  /**
   * 注册、旧库迁移和反查共用的唯一键。先按 PIDS 的大写规则合并同码，再转成数据库的小写键。 旧库可能有非 ASCII 字母，额外按 Java 忽略大小写的单码点规则归并，再展开多字符大写。
   */
  public static String codeKey(String code) {
    if (code == null) {
      return "";
    }
    String value = code.trim();
    if (CODE.matcher(value).matches()) {
      return value.toLowerCase(Locale.ROOT);
    }
    StringBuilder folded = new StringBuilder();
    value
        .toUpperCase(Locale.ROOT)
        .codePoints()
        .map(Character::toLowerCase)
        .forEach(folded::appendCodePoint);
    return folded.toString().toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT);
  }

  public Operator {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(code, "code");
    Objects.requireNonNull(companyId, "companyId");
    Objects.requireNonNull(name, "name");
    secondaryName = secondaryName == null ? Optional.empty() : secondaryName;
    colorTheme = colorTheme == null ? Optional.empty() : colorTheme;
    description = description == null ? Optional.empty() : description;
    metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    Objects.requireNonNull(createdAt, "createdAt");
    Objects.requireNonNull(updatedAt, "updatedAt");
  }
}
