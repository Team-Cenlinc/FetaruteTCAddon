package org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/** 仅属于这一班加开的用途、编组和动力选择。预约单与派车票共用同一编码，避免重启后丢掉选车。 */
public record ExtraOptions(Optional<Type> type, Optional<String> consist, boolean syncConfig) {
  public static final ExtraOptions DEFAULT =
      new ExtraOptions(Optional.empty(), Optional.empty(), false);

  /** 旅客信息用途，与交路的停站模式、列车的物理车种相互独立。 */
  public enum Type {
    SPECIAL,
    CHARTER,
    TEST_RUN,
    MAINTENANCE;

    /** 命令与运行标签共用的用途解析。 */
    public static Optional<Type> parse(String raw) {
      if (raw == null) {
        return Optional.empty();
      }
      try {
        return Optional.of(valueOf(raw.strip().toUpperCase(Locale.ROOT)));
      } catch (IllegalArgumentException ignored) {
        return Optional.empty();
      }
    }
  }

  public ExtraOptions {
    Objects.requireNonNull(type);
    consist = consist.map(String::strip).filter(value -> !value.isEmpty());
  }

  /** 车型可能含分隔符，按 UTF-8 编码。默认加开不改变已有标识。 */
  public String encode() {
    if (equals(DEFAULT)) {
      return "";
    }
    return type.map(Type::name).orElse("")
        + ":"
        + (syncConfig ? "1" : "0")
        + ":"
        + consist
            .map(
                value ->
                    Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(value.getBytes(StandardCharsets.UTF_8)))
            .orElse("");
  }

  /** 旧版没有附加字段。损坏的预约拒绝恢复，不能静默换车型。 */
  public static ExtraOptions decode(String raw) {
    if (raw.isEmpty()) {
      return DEFAULT;
    }
    String[] fields = raw.split(":", -1);
    if (fields.length != 3 || !(fields[1].equals("0") || fields[1].equals("1"))) {
      throw new IllegalArgumentException("无效加开参数");
    }
    return new ExtraOptions(
        fields[0].isEmpty() ? Optional.empty() : Optional.of(Type.valueOf(fields[0])),
        Optional.of(new String(Base64.getUrlDecoder().decode(fields[2]), StandardCharsets.UTF_8)),
        fields[1].equals("1"));
  }
}
