package org.fetarute.fetaruteTCAddon.dispatcher.runtime.autoblock;

import com.bergerkiller.bukkit.tc.PowerState;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.rails.RailLookup;
import java.util.Objects;
import java.util.Optional;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.NodeSignLines;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;

/**
 * 自动闭塞点的假牌子：车头越过闭塞点时用它发一次与真牌子相同的 TrainCarts 牌子事件。
 *
 * <p>这是 TrainCarts 支持的写法（TCC 的节点牌子同样是 {@link RailLookup.TrackedFakeSign}）：事件照常经过 Bukkit 分发，调度监听器按
 * {@link #definition()} 认出节点，推进与旁路规则都沿用真牌子那一套。牌子文字没有对应的 SignAction，TrainCarts 只分发事件、不执行动作。
 */
public final class AutoBlockSign extends RailLookup.TrackedFakeSign {

  /** 牌子第二行：只用于日志与诊断，没有对应的 SignAction。 */
  public static final String ACTION_LINE = "fta-autoblock";

  private final NodeId nodeId;

  /**
   * @param rail 闭塞点所在的轨道段
   * @param nodeId 闭塞点 ID
   */
  public AutoBlockSign(RailPiece rail, NodeId nodeId) {
    super(Objects.requireNonNull(rail, "rail"));
    this.nodeId = Objects.requireNonNull(nodeId, "nodeId");
  }

  /** 调度监听器使用的节点定义。 */
  public SignNodeDefinition definition() {
    return new SignNodeDefinition(nodeId, NodeType.AUTO_BLOCK, Optional.empty(), Optional.empty());
  }

  @Override
  public String getLine(int index) throws IndexOutOfBoundsException {
    return switch (index) {
      case 0 -> NodeSignLines.HEADER;
      case 1 -> ACTION_LINE;
      case 2 -> nodeId.value();
      case 3 -> "";
      default -> throw new IndexOutOfBoundsException(index);
    };
  }

  /** 牌子文字由闭塞点决定，不可改写。 */
  @Override
  public void setLine(int index, String line) throws IndexOutOfBoundsException {
    if (index < 0 || index > 3) {
      throw new IndexOutOfBoundsException(index);
    }
  }

  @Override
  public Object getUniqueKey() {
    return "fta-autoblock:" + nodeId.value();
  }

  @Override
  public boolean verify() {
    return true;
  }

  @Override
  public boolean isRemoved() {
    return false;
  }

  @Override
  public BlockFace getFacing() {
    return BlockFace.NORTH;
  }

  @Override
  public Block getAttachedBlock() {
    return getRail().block();
  }

  @Override
  public String[] getExtraLines() {
    return new String[0];
  }

  @Override
  public PowerState getPower(BlockFace from) {
    return PowerState.NONE;
  }
}
