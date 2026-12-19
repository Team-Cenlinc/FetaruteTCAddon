package org.fetarute.fetaruteTCAddon.drive.crew;

import java.util.Locale;

/** 呼叫信号员的乘务员：驾驶员或车掌。信号员的控制台与提醒据此写明是谁在呼叫。 */
public enum CallerRole {
  /** 驾驶员（人工驾驶或 ATO）。 */
  DRIVER,
  /** 车掌。 */
  GUARD,
  /** 站长（在站台上，呼叫停在或开过所辖股道的列车所在的信号楼）。 */
  STATION_MASTER,
  /** 列检员（在车库，呼叫进出车库的进路所在的信号楼）。 */
  INSPECTOR;

  /** 语言键里的写法。 */
  public String key() {
    return name().toLowerCase(Locale.ROOT);
  }
}
