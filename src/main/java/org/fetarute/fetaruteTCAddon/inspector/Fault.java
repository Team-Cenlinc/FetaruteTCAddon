package org.fetarute.fetaruteTCAddon.inspector;

import java.util.List;
import java.util.Locale;

/** 第一期的毛病。声音只分轻重，听出轻重就知道怎么处置。 */
enum Fault {
  /** 螺栓松动。 */
  LOOSE_BOLT(Severity.MINOR, InspectionPoint.Kind.BOGIE),
  /** 风管漏风：近处另有嘶嘶声与白汽。 */
  AIR_LEAK(Severity.MINOR, InspectionPoint.Kind.COUPLER),
  /** 车下设备松动。 */
  LOOSE_EQUIPMENT(Severity.MINOR, InspectionPoint.Kind.UNDERFRAME),
  /** 踏面擦伤。 */
  WHEEL_FLAT(Severity.GENERAL, InspectionPoint.Kind.BOGIE),
  /** 车钩或电连接器异常。 */
  COUPLER_DEFECT(Severity.GENERAL, InspectionPoint.Kind.COUPLER);

  /** 轻重。 */
  enum Severity {
    /** 轻微：就地处理。 */
    MINOR,
    /** 一般：扣修。 */
    GENERAL
  }

  private final Severity severity;
  private final InspectionPoint.Kind kind;

  Fault(Severity severity, InspectionPoint.Kind kind) {
    this.severity = severity;
    this.kind = kind;
  }

  Severity severity() {
    return severity;
  }

  InspectionPoint.Kind kind() {
    return kind;
  }

  /** 敲起来是什么声音。 */
  KnockSound sound() {
    return severity == Severity.MINOR ? KnockSound.LOOSE : KnockSound.DAMAGED;
  }

  /** 这个位置这个轻重的毛病；没有这种组合时为空表。 */
  static List<Fault> of(Severity severity, InspectionPoint.Kind kind) {
    return java.util.Arrays.stream(values())
        .filter(fault -> fault.severity == severity && fault.kind == kind)
        .toList();
  }

  /** 语言文件里的键名。 */
  String key() {
    return name().toLowerCase(Locale.ROOT).replace('_', '-');
  }
}
