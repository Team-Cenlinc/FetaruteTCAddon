package org.fetarute.fetaruteTCAddon.dispatcher.sign;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import org.bukkit.block.Block;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.bukkit.entity.Player;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.plugin.PluginManager;

/**
 * 由命令往实体牌子正面写文本，走和玩家手写牌子同一套建牌流程。
 *
 * <p>先以执行命令的玩家发一次改牌事件：TrainCarts 经 BKCommonLib
 * 接到它，先撤掉牌子原有内容的登记，再调用节点牌子的建牌逻辑（查重名、写注册表与存储、开门方向提醒）；保护类插件也照常把关。事件没被取消才把文本写进牌子，和玩家改完牌子由服务器写入的顺序一致。
 */
public final class RealSignWriter {

  /** 写入结果。 */
  public enum Outcome {
    /** 已写入。 */
    WRITTEN,
    /** 建牌流程拒绝了这次改动（重名、没有权限等），牌子没动。 */
    REJECTED,
    /** 目标方块不是牌子。 */
    NOT_A_SIGN
  }

  private static final int LINES = 4;

  private RealSignWriter() {}

  /**
   * @param target 牌子方块
   * @param player 改牌人，即执行命令的玩家
   * @param lines 正面各行，不足四行的按空行算
   * @param events 发事件用的插件管理器
   */
  public static Outcome write(Block target, Player player, String[] lines, PluginManager events) {
    Objects.requireNonNull(target, "target");
    Objects.requireNonNull(player, "player");
    Objects.requireNonNull(lines, "lines");
    Objects.requireNonNull(events, "events");
    if (!(target.getState() instanceof Sign)) {
      return Outcome.NOT_A_SIGN;
    }
    List<Component> wanted = new ArrayList<>(LINES);
    for (int i = 0; i < LINES; i++) {
      String line = i < lines.length ? lines[i] : null;
      wanted.add(line == null ? Component.empty() : Component.text(line));
    }
    SignChangeEvent change = new SignChangeEvent(target, player, wanted, Side.FRONT);
    events.callEvent(change);
    if (change.isCancelled()) {
      return Outcome.REJECTED;
    }
    // 事件期间监听者可能动过方块：重新取方块状态再写，文本以事件里的为准（监听者可能改过）
    if (!(target.getState() instanceof Sign sign)) {
      return Outcome.REJECTED;
    }
    SignSide front = sign.getSide(Side.FRONT);
    for (int i = 0; i < LINES; i++) {
      Component line = change.line(i);
      front.line(i, line == null ? Component.empty() : line);
    }
    sign.update(true, false);
    return Outcome.WRITTEN;
  }
}
