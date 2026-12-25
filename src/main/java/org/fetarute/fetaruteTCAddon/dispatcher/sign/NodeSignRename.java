package org.fetarute.fetaruteTCAddon.dispatcher.sign;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.block.Block;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.entity.Player;
import org.bukkit.event.block.SignChangeEvent;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;

/** 对单块牌子预先捕获原值。提交失败时仅恢复本次写过的那一面或那组虚拟牌。 */
public record NodeSignRename(Runnable write, Runnable restore) {
  private static final PlainTextComponentSerializer PLAIN =
      PlainTextComponentSerializer.plainText();

  /** 只换节点开头的代码，保留双行 ID、开门方向、出库编组与牌头。新旧文本都必须能由建图解析器识别。 */
  public static Optional<String[]> replace(
      String[] lines, RailNodeRecord old, RailNodeRecord next) {
    var before = NodeSignDefinitionParser.parseLines(lines);
    if (before.isEmpty()
        || !before.get().nodeId().equals(old.nodeId())
        || before.get().nodeType() != old.nodeType()) {
      return Optional.empty();
    }
    String prefix = prefix(old);
    for (int i = 2; i < Math.min(lines.length, 4); i++) {
      if (lines[i] == null) {
        continue;
      }
      int offset = lines[i].indexOf(prefix);
      if (offset < 0) {
        continue;
      }
      String[] changed = lines.clone();
      changed[i] =
          lines[i].substring(0, offset)
              + prefix(next)
              + lines[i].substring(offset + prefix.length());
      if (NodeSignDefinitionParser.parseLines(changed)
          .filter(
              d ->
                  d.nodeId().equals(next.nodeId())
                      && d.nodeType() == old.nodeType()
                      && d.doorDirection().equals(before.get().doorDirection()))
          .isPresent()) {
        return Optional.of(changed);
      }
    }
    return Optional.empty();
  }

  private static String prefix(RailNodeRecord row) {
    String id = row.nodeId().value();
    return id.substring(0, id.indexOf(':') + 1);
  }

  /** 实体牌仍要经过保护插件。监听器重写、取消、牌面与预览不一致或方块已变都中止本次操作。 */
  public static NodeSignRename real(
      Player player, Sign sign, RailNodeRecord old, RailNodeRecord next) {
    Block block = sign.getBlock();
    Side side = NodeSignDefinitionParser.sideOf(sign, old.nodeId()).orElseThrow(() -> invalid(old));
    List<Component> original = List.copyOf(sign.getSide(side).lines());
    String[] lines = original.stream().map(PLAIN::serialize).toArray(String[]::new);
    String[] changed = replace(lines, old, next).orElseThrow(() -> invalid(old));
    List<Component> wanted = new ArrayList<>(original);
    for (int i = 2; i < 4; i++) {
      if (lines[i].equals(changed[i])) {
        continue;
      }
      Component line =
          original
              .get(i)
              .replaceText(c -> c.matchLiteral(prefix(old)).once().replacement(prefix(next)));
      if (!PLAIN.serialize(line).equals(changed[i])) {
        throw invalid(old);
      }
      wanted.set(i, line);
    }
    return new NodeSignRename(
        () -> {
          var event = new SignChangeEvent(block, player, new ArrayList<>(wanted), side);
          player.getServer().getPluginManager().callEvent(event);
          if (event.isCancelled() || !wanted.equals(event.lines())) {
            throw invalid(old);
          }
          update(block, side, original, wanted, old);
        },
        () -> update(block, side, wanted, original, old));
  }

  private static void update(
      Block block, Side side, List<Component> from, List<Component> to, RailNodeRecord old) {
    if (!(block.getState() instanceof Sign current)) {
      throw invalid(old);
    }
    var surface = current.getSide(side);
    if (surface.lines().equals(to)) {
      return;
    }
    if (!surface.lines().equals(from)) {
      throw invalid(old);
    }
    for (int i = 0; i < 4; i++) {
      surface.line(i, to.get(i));
    }
    if (!current.update(false, false)) {
      throw invalid(old);
    }
    if (!(block.getState() instanceof Sign written) || !written.getSide(side).lines().equals(to)) {
      throw invalid(old);
    }
  }

  /** 诊断信息保留节点和方块坐标，便于找到被保护、移动或已经拆掉的牌子。 */
  public static IllegalStateException invalid(RailNodeRecord n) {
    return new IllegalStateException(
        n.nodeId() + " @ " + n.worldId() + " (" + n.x() + "," + n.y() + "," + n.z() + ")");
  }
}
