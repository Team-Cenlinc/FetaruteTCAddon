package org.fetarute.fetaruteTCAddon.dispatcher.sign;

import com.bergerkiller.bukkit.tc.SignActionHeader;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.action.AutoStationDoorDirection;

/**
 * 由命令写牌子时的牌子文本：拼四行、校验，并决定一个节点上是新加还是替换。
 *
 * <p>校验与手写牌子走同一套解析，命令写出的牌子不会和手写的认法不同。
 */
public final class NodeSignLines {

  /** 插件写出的牌子一律用常开牌头，不依赖红石。 */
  public static final String HEADER = "[+train]";

  private static final Set<String> NODE_ACTIONS = Set.of("waypoint", "autostation", "depot");

  /** 同一个节点上互相替换的一类牌子。 */
  public enum Family {
    NODE,
    STOP_MARK,
    /** 寻路道岔：TrainCarts 的牌子，不算本插件的牌子。 */
    SWITCHER
  }

  /** 这个节点上这块牌子怎么写：加一块、换掉第 {@code index} 块、不用动，或已有多块分不清换哪块。 */
  public record Plan(Action action, int index) {
    /** 写法。 */
    public enum Action {
      ADD,
      REPLACE,
      UNCHANGED,
      AMBIGUOUS
    }
  }

  private NodeSignLines() {}

  /**
   * @param id 节点 ID，须是区间点、咽喉点一类
   * @return 节点 ID 无效时为空
   */
  public static Optional<String[]> waypoint(String id) {
    return node("waypoint", id, "");
  }

  /**
   * @param id 节点 ID，须是车站股道
   * @param door 开门方向
   * @return 节点 ID 无效时为空；开门方向先用 {@link #validDoor} 查
   */
  public static Optional<String[]> autoStation(String id, String door) {
    return node("autostation", id, door.trim().toUpperCase(Locale.ROOT));
  }

  /**
   * @param id 节点 ID，须是车库股道
   * @param pattern 可选的 spawn pattern（第 4 行）
   * @return 节点 ID 无效时为空
   */
  public static Optional<String[]> depot(String id, String pattern) {
    return node("depot", id, pattern == null ? "" : pattern.trim());
  }

  /**
   * @param car {@code car:} 那一项
   * @param door 可选的 {@code door:} 那一项
   * @return 写得不对时为空
   */
  public static Optional<String[]> stopMark(String car, String door) {
    String doors = door == null ? "" : door.trim();
    return StopMarkSign.parse(car, doors)
        .map(ignored -> new String[] {HEADER, StopMarkSign.TYPE, car.trim(), doors});
  }

  /** 寻路道岔牌子：第三、四行空着，TrainCarts 按列车目的地扳道岔。 */
  public static String[] switcher() {
    return new String[] {HEADER, "switcher", "", ""};
  }

  /**
   * 手工配的扳道逻辑，命令不替换也不加寻路道岔：写了条件或 tag 的道岔牌子；或牌头不是 {@code [train]}、{@code [+train]} 的寻路道岔
   * （反相红石、逐车厢触发、限方向等），换成常开牌头会改掉原意。
   */
  public static boolean isConditionalSwitcher(String[] lines) {
    SwitcherSignDefinitionParser.Kind kind = switcherKindOf(lines);
    if (kind != SwitcherSignDefinitionParser.Kind.PATHFINDING) {
      return kind == SwitcherSignDefinitionParser.Kind.CONDITIONAL;
    }
    String header = lineOf(lines, 0).trim();
    return !HEADER.equalsIgnoreCase(header) && !"[train]".equalsIgnoreCase(header);
  }

  /** 本插件自己的牌子（节点牌子、停车位置标），{@code /fta node clear} 只摘这些。 */
  public static boolean isFtaSign(String[] lines) {
    return familyOf(lines).filter(family -> family != Family.SWITCHER).isPresent();
  }

  /** 手写牌子写不写得对的同一标准：能认出方向，或显式写 {@code NONE}。 */
  public static boolean validDoor(String door) {
    return door != null
        && ("NONE".equalsIgnoreCase(door.trim())
            || AutoStationDoorDirection.parse(door) != AutoStationDoorDirection.NONE);
  }

  /** 这块牌子属于哪一类；写错 ID 的节点牌子也算节点牌子，这样能被命令换掉。写了条件的道岔牌子不归任何一类。 */
  public static Optional<Family> familyOf(String[] lines) {
    if (lines == null || lines.length < 2) {
      return Optional.empty();
    }
    SignActionHeader header = SignActionHeader.parse(lines[0] == null ? "" : lines[0].trim());
    if (header == null || (!header.isTrain() && !header.isCart())) {
      return Optional.empty();
    }
    String action = lines[1] == null ? "" : lines[1].trim().toLowerCase(Locale.ROOT);
    if (NODE_ACTIONS.contains(action)) {
      return Optional.of(Family.NODE);
    }
    if (StopMarkSign.isStopMark(action)) {
      return Optional.of(Family.STOP_MARK);
    }
    return switcherKindOf(lines) == SwitcherSignDefinitionParser.Kind.PATHFINDING
        ? Optional.of(Family.SWITCHER)
        : Optional.empty();
  }

  private static SwitcherSignDefinitionParser.Kind switcherKindOf(String[] lines) {
    if (lines == null || lines.length < 2) {
      return SwitcherSignDefinitionParser.Kind.NONE;
    }
    return SwitcherSignDefinitionParser.kindOf(
        SignActionHeader.parse(lineOf(lines, 0).trim()),
        lineOf(lines, 1),
        lineOf(lines, 2),
        lineOf(lines, 3));
  }

  private static String lineOf(String[] lines, int index) {
    return index < lines.length && lines[index] != null ? lines[index] : "";
  }

  /**
   * @param existing 节点上现有各块牌子的文本
   * @param wanted 要写的牌子
   */
  public static Plan plan(List<String[]> existing, String[] wanted) {
    Optional<Family> family = familyOf(wanted);
    int found = -1;
    for (int i = 0; i < existing.size(); i++) {
      if (familyOf(existing.get(i)).equals(family)) {
        if (found >= 0) {
          return new Plan(Plan.Action.AMBIGUOUS, -1);
        }
        found = i;
      }
    }
    if (found < 0) {
      return new Plan(Plan.Action.ADD, -1);
    }
    return Arrays.equals(existing.get(found), wanted)
        ? new Plan(Plan.Action.UNCHANGED, found)
        : new Plan(Plan.Action.REPLACE, found);
  }

  private static Optional<String[]> node(String action, String id, String fourth) {
    String trimmed = id == null ? "" : id.trim();
    return NodeSignDefinitionParser.parseLines(new String[] {HEADER, action, trimmed, ""})
        .map(definition -> new String[] {HEADER, action, definition.nodeId().value(), fourth});
  }
}
