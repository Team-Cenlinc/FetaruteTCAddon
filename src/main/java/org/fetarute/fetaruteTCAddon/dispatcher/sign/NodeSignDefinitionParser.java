package org.fetarute.fetaruteTCAddon.dispatcher.sign;

import com.bergerkiller.bukkit.tc.SignActionHeader;
import com.bergerkiller.bukkit.tc.rails.RailLookup.TrackedSign;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointKind;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.action.AutoStationDoorDirection;

/** 从牌子方块解析节点定义（waypoint/autostation/depot）；autostation 另记下第 4 行的开门方向。 */
public final class NodeSignDefinitionParser {

  private static final PlainTextComponentSerializer PLAIN_TEXT =
      PlainTextComponentSerializer.plainText();

  private NodeSignDefinitionParser() {}

  public static Optional<SignNodeDefinition> parse(Sign sign) {
    if (sign == null) {
      return Optional.empty();
    }

    return parseFromSide(sign, Side.FRONT).or(() -> parseFromSide(sign, Side.BACK));
  }

  /**
   * 实体牌子上写着这个节点的那一面：两面分别解析、按节点 ID 核对，正面优先。
   *
   * <p>与建图同一口径：TrainCarts 把实体牌子的两面各当一块牌子，任何一面写着这个节点都算。
   *
   * @return 两面都不是这个节点的牌子时为空
   */
  public static Optional<Side> sideOf(Sign sign, NodeId nodeId) {
    if (sign == null || nodeId == null) {
      return Optional.empty();
    }
    for (Side side : List.of(Side.FRONT, Side.BACK)) {
      if (parseFromSide(sign, side)
          .filter(definition -> definition.nodeId().equals(nodeId))
          .isPresent()) {
        return Optional.of(side);
      }
    }
    return Optional.empty();
  }

  /** 按 TC 实际关联的牌面读取，不能用另一面替代该面的节点。 */
  static Optional<SignNodeDefinition> parseFromSide(Sign sign, Side side) {
    String trainHeader = safeLine(sign, side, 0).trim();
    SignActionHeader parsedHeader = SignActionHeader.parse(trainHeader);
    if (parsedHeader == null || (!parsedHeader.isTrain() && !parsedHeader.isCart())) {
      return Optional.empty();
    }
    String header = safeLine(sign, side, 1).trim().toLowerCase(java.util.Locale.ROOT);
    return parseBody(header, safeLine(sign, side, 2), safeLine(sign, side, 3));
  }

  /**
   * 解析 TrainCarts 的 {@link TrackedSign}（包含 TCCoasters 的 TrackNodeSign 虚拟牌子）。
   *
   * <p>注意：TCC 的虚拟牌子并不是 Bukkit 的 {@link Sign} tile entity，因此不能依赖 world.getTileEntities() 扫描； 必须通过
   * TrainCarts 的 {@link TrackedSign#getLine(int)} 读取文本。
   */
  public static Optional<SignNodeDefinition> parse(TrackedSign trackedSign) {
    if (trackedSign == null) {
      return Optional.empty();
    }
    SignActionHeader header = trackedSign.getHeader();
    if (header == null || (!header.isTrain() && !header.isCart())) {
      return Optional.empty();
    }

    String action = safeLine(trackedSign, 1).trim().toLowerCase(java.util.Locale.ROOT);
    return parseBody(action, safeLine(trackedSign, 2), safeLine(trackedSign, 3));
  }

  /**
   * 解析一组牌子文本：TCC 节点上已摘下、还没挂上的牌子没有 {@link TrackedSign} 可读。
   *
   * @param lines 牌子各行，不足四行的按空行算
   */
  public static Optional<SignNodeDefinition> parseLines(String[] lines) {
    if (lines == null || lines.length < 2) {
      return Optional.empty();
    }
    SignActionHeader header = SignActionHeader.parse(lines[0] == null ? "" : lines[0].trim());
    if (header == null || (!header.isTrain() && !header.isCart())) {
      return Optional.empty();
    }
    String action = lines[1] == null ? "" : lines[1].trim().toLowerCase(java.util.Locale.ROOT);
    return parseBody(action, lines.length > 2 ? lines[2] : "", lines.length > 3 ? lines[3] : "");
  }

  /** 第 2 行之后的正文：真实牌子、虚拟牌子与牌子文本都走这里。 */
  private static Optional<SignNodeDefinition> parseBody(String action, String line2, String line3) {
    NodeType nodeType;
    EnumSet<WaypointKind> expectedKinds;
    switch (action) {
      case "waypoint" -> {
        nodeType = NodeType.WAYPOINT;
        expectedKinds =
            EnumSet.of(
                WaypointKind.INTERVAL, WaypointKind.STATION_THROAT, WaypointKind.DEPOT_THROAT);
      }
      case "autostation" -> {
        nodeType = NodeType.STATION;
        expectedKinds = EnumSet.of(WaypointKind.STATION);
      }
      case "depot" -> {
        nodeType = NodeType.DEPOT;
        expectedKinds = EnumSet.of(WaypointKind.DEPOT);
      }
      default -> {
        return Optional.empty();
      }
    }
    Optional<String> doorDirection =
        "autostation".equals(action) ? doorDirectionOf(line3) : Optional.empty();
    return parseNodeIdFromLines(line2, line3, nodeType)
        .filter(
            def ->
                def.waypointMetadata()
                    .map(metadata -> expectedKinds.contains(metadata.kind()))
                    .orElse(false))
        .map(def -> def.withDoorDirection(doorDirection));
  }

  /**
   * AutoStation 牌子第 4 行的开门方向：识别得出方向（含 {@code BOTH}）时返回枚举名，空行、{@code NONE} 或识别不了时为空。
   *
   * <p>节点 ID 被拆到第 3、4 行时，第 4 行是 ID 的后半截（带冒号或是股道号），解析结果为 {@code NONE}，不会被误当成开门方向。
   */
  public static Optional<String> doorDirectionOf(String line) {
    AutoStationDoorDirection direction = AutoStationDoorDirection.parse(line);
    return direction == AutoStationDoorDirection.NONE
        ? Optional.empty()
        : Optional.of(direction.name());
  }

  private static Optional<SignNodeDefinition> parseNodeIdFromLines(
      String line2, String line3, NodeType nodeType) {
    if (nodeType == null) {
      return Optional.empty();
    }

    // 牌子第 3/4 行经常因为长度限制被拆行，或因粘贴/编辑带上引号、括号等符号。
    // 这里做“宽松提取 + 逐个尝试解析”，确保在扫描/拆牌清理等场景下也能稳定从文本回退解析出 NodeId。
    java.util.List<String> candidates = new java.util.ArrayList<>(8);
    if (line2 != null && !line2.isBlank()) {
      candidates.add(line2);
    }
    if (line3 != null && !line3.isBlank()) {
      candidates.add(line3);
    }
    if (line2 != null && !line2.isBlank() && line3 != null && !line3.isBlank()) {
      candidates.add(line2.trim() + line3.trim());
    }

    if (line2 != null && !line2.isBlank()) {
      for (String token : line2.trim().split("\\s+")) {
        if (!token.isBlank()) {
          candidates.add(token);
        }
      }
    }
    if (line3 != null && !line3.isBlank()) {
      for (String token : line3.trim().split("\\s+")) {
        if (!token.isBlank()) {
          candidates.add(token);
        }
      }
    }

    for (String raw : candidates) {
      String normalized = normalizeToken(raw);
      Optional<SignNodeDefinition> parsed = SignTextParser.parseWaypointLike(normalized, nodeType);
      if (parsed.isPresent()) {
        return parsed;
      }
    }
    return Optional.empty();
  }

  private static String normalizeToken(String raw) {
    if (raw == null) {
      return "";
    }
    String trimmed = raw.trim();
    if (trimmed.isEmpty()) {
      return "";
    }

    int start = 0;
    int end = trimmed.length();
    while (start < end && shouldTrim(trimmed.charAt(start))) {
      start++;
    }
    while (end > start && shouldTrim(trimmed.charAt(end - 1))) {
      end--;
    }
    return trimmed.substring(start, end).trim();
  }

  private static boolean shouldTrim(char c) {
    if (Character.isLetterOrDigit(c)) {
      return false;
    }
    return c != ':' && c != '_' && c != '-';
  }

  private static String safeLine(TrackedSign trackedSign, int index) {
    try {
      String value = trackedSign.getLine(index);
      return value != null ? value : "";
    } catch (IndexOutOfBoundsException ex) {
      return "";
    }
  }

  /**
   * 安全读取牌子文本行，兼容 TrainCarts FakeSign 的旧 API。
   *
   * <p>若 SignSide#line 不可用则回退到旧的 Sign#getLine（仅正面）。
   */
  private static String safeLine(Sign sign, Side side, int index) {
    if (sign == null) {
      return "";
    }
    try {
      SignSide view = sign.getSide(side);
      return PLAIN_TEXT.serialize(view.line(index));
    } catch (AbstractMethodError | NoSuchMethodError ex) {
      // 兼容 TrainCarts 的 FakeSign 仍使用旧 Sign API。
      if (side != Side.FRONT) {
        return "";
      }
      return safeLegacyLine(sign, index);
    } catch (IndexOutOfBoundsException ex) {
      return "";
    }
  }

  /** 旧版 Sign API 的安全读取。 */
  private static String safeLegacyLine(Sign sign, int index) {
    return readLegacyLine(sign, index);
  }

  private static String readLegacyLine(Sign sign, int index) {
    if (sign == null) {
      return "";
    }
    try {
      Method method = sign.getClass().getMethod("getLine", int.class);
      Object value = method.invoke(sign, index);
      return value == null ? "" : value.toString();
    } catch (NoSuchMethodException | IllegalAccessException ex) {
      return "";
    } catch (InvocationTargetException ex) {
      Throwable cause = ex.getCause();
      if (cause instanceof IndexOutOfBoundsException) {
        return "";
      }
      return "";
    }
  }
}
