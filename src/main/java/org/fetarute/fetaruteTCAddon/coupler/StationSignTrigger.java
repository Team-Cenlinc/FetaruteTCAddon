package org.fetarute.fetaruteTCAddon.coupler;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import com.bergerkiller.bukkit.tc.rails.RailLookup;
import com.bergerkiller.bukkit.tc.signactions.SignAction;
import com.bergerkiller.bukkit.tc.signactions.SignActionType;
import java.util.Optional;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.NodeSignDefinitionParser;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.NodeSignRailLookup;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;

/** 对列车重新触发一条股道的车站牌子：拆挂之后车身没有再压过牌子，新拼成或新拆出的列车要在本站重新走一遍到站、开门、停站与发车。只在主线程调用。 */
public final class StationSignTrigger {

  private StationSignTrigger() {}

  /**
   * @return 触发了时为空；否则为失败原因（{@code sign-missing} 或异常）
   */
  static Optional<String> arrive(FetaruteTCAddon plugin, MinecartGroup group, NodeId platform) {
    if (group == null || !group.isValid()) {
      return Optional.of("group-invalid");
    }
    SignNodeRegistry registry = plugin.getSignNodeRegistry();
    Optional<SignNodeRegistry.SignNodeInfo> sign =
        registry == null ? Optional.empty() : registry.findByNodeId(platform, null);
    World world = sign.map(info -> Bukkit.getWorld(info.worldId())).orElse(null);
    if (sign.isEmpty() || world == null) {
      return Optional.of("sign-missing");
    }
    Block block = world.getBlockAt(sign.get().x(), sign.get().y(), sign.get().z());
    try {
      Optional<RailLookup.TrackedSign> tracked = signAt(block, platform);
      if (tracked.isEmpty()) {
        return Optional.of("sign-missing");
      }
      SignAction.executeAll(new SignActionEvent(tracked.get(), group), SignActionType.GROUP_ENTER);
      return Optional.empty();
    } catch (RuntimeException ex) {
      return Optional.of(ex.toString());
    }
  }

  /**
   * 注册位置上这个站台的牌子。
   *
   * <p>实体牌子两面都看、按节点 ID 核对，取写着这个站台的那一面，写的不是它就不算。TCC 节点牌子没有牌子方块，注册位置是轨道方块，要从轨道上取虚拟牌子。
   *
   * @return 位置上没有这个站台的牌子时为空
   */
  public static Optional<RailLookup.TrackedSign> signAt(Block block, NodeId platform) {
    Optional<Side> side =
        block.getState() instanceof Sign sign
            ? NodeSignDefinitionParser.sideOf(sign, platform)
            : Optional.empty();
    if (side.isPresent()) {
      return Optional.of(RailLookup.TrackedSign.forRealSign(block, side.get() == Side.FRONT, null));
    }
    return NodeSignRailLookup.findVirtualSign(block, platform);
  }
}
