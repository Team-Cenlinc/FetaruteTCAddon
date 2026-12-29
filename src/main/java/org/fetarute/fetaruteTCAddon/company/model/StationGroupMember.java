package org.fetarute.fetaruteTCAddon.company.model;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 车站组成员。
 *
 * @param groupId 所属车站组
 * @param stationId 成员车站（全局唯一：一个车站最多属于一个组）
 * @param transferType 从组内其他车站换乘到本站的方式
 * @param walkSeconds 换乘步行秒数（可选）
 * @param sortOrder 组内排序，小的在前
 * @param badge 本组为该成员指定的单字场标，未指定时由站牌按名称排版
 */
public record StationGroupMember(
    UUID groupId,
    UUID stationId,
    StationTransferType transferType,
    Optional<Integer> walkSeconds,
    int sortOrder,
    Optional<String> badge) {
  public StationGroupMember(
      UUID groupId,
      UUID stationId,
      StationTransferType transferType,
      Optional<Integer> walkSeconds,
      int sortOrder) {
    this(groupId, stationId, transferType, walkSeconds, sortOrder, Optional.empty());
  }

  /** 按 Unicode 码点判断，避免把扩展区汉字误算成两个字符。 */
  public static boolean validBadge(String value) {
    return value.codePointCount(0, value.length()) == 1
        && Character.isLetterOrDigit(value.codePointAt(0));
  }

  /** 字母大小写视为相同场标，避免在点阵屏上无法辨别。 */
  public boolean usesBadge(String label) {
    return badge.filter(label::equalsIgnoreCase).isPresent();
  }

  public StationGroupMember {
    Objects.requireNonNull(badge, "badge");
    if (badge.isPresent() && !validBadge(badge.get())) {
      throw new IllegalArgumentException("场标须为单个文字或数字");
    }
    Objects.requireNonNull(groupId, "groupId");
    Objects.requireNonNull(stationId, "stationId");
    Objects.requireNonNull(transferType, "transferType");
    walkSeconds = walkSeconds == null ? Optional.empty() : walkSeconds.filter(value -> value >= 0);
  }
}
