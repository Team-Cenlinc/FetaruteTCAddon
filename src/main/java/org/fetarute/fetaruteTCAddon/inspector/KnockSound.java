package org.fetarute.fetaruteTCAddon.inspector;

import java.util.Locale;

/** 敲击听到的三种声音：开头是同一个锤击声，靠余音区分。 */
enum KnockSound {
  /** 正常：明亮的长余音。 */
  NORMAL,
  /** 松动：金属松动的碎响，对应轻微毛病。 */
  LOOSE,
  /** 损伤：戛然而止的闷响，对应一般毛病。 */
  DAMAGED;

  /** 配置与语言文件里的键名。 */
  String key() {
    return name().toLowerCase(Locale.ROOT);
  }
}
