package org.fetarute.fetaruteTCAddon.display.pids;

import java.util.Objects;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.ExtraOptions;

/** 交路在现有站台屏上的特殊用途。只影响旅客信息，不改变停车、开门或行车授权。 */
public sealed interface PidsSpecialService {

  /** 手动加开与表定工程车共用同一种警示。 */
  static PidsSpecialService of(ExtraOptions.Type type) {
    return type == ExtraOptions.Type.MAINTENANCE ? Maintenance.INSTANCE : new Extra(type);
  }

  /** 加开用途只在本趟生效。 */
  record Extra(ExtraOptions.Type type) implements PidsSpecialService {}

  /** 工程车在作业停车时也不载客，不能由线路维修状态推断。 */
  enum Maintenance implements PidsSpecialService {
    INSTANCE
  }

  /** 配置中存特急爱称，站牌快照中存含表定序号的显示名。 */
  record LimitedExpress(String name, Optional<String> secondaryName) implements PidsSpecialService {
    public LimitedExpress(String name) {
      this(name, Optional.empty());
    }

    /** 两种语言使用同一表定班次序号，未配副名时不凭空生成编号。 */
    LimitedExpress numbered(int number) {
      String suffix = String.format(java.util.Locale.ROOT, " %02d", number);
      return new LimitedExpress(name + suffix, secondaryName.map(value -> value + suffix));
    }

    public LimitedExpress {
      name = Objects.requireNonNull(name).strip();
      secondaryName =
          Objects.requireNonNull(secondaryName)
              .map(String::strip)
              .filter(value -> !value.isEmpty());
      if (name.isEmpty()) {
        throw new IllegalArgumentException("特急爱称不能为空");
      }
    }
  }
}
