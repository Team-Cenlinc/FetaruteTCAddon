package org.fetarute.fetaruteTCAddon.dispatcher.graph.build;

import java.util.List;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.integration.tcc.TccNodeSignRails;

/** 虚拟牌子所在的轨道方块：扫方块实体找不到它们，要问 TCCoasters。 */
public final class VirtualSignRails {

  private VirtualSignRails() {}

  /**
   * @param world 世界
   * @param warnLogger 读不出来时的告警：这时建出来的图会缺 TCC 节点
   * @return 没装 TCCoasters 或读不出来时为空
   */
  public static List<RailBlockPos> of(World world, Consumer<String> warnLogger) {
    try {
      var coasters = Bukkit.getPluginManager().getPlugin("TCCoasters");
      return coasters == null || !coasters.isEnabled()
          ? List.of()
          : TccNodeSignRails.of(coasters, world);
    } catch (RuntimeException | LinkageError ex) {
      warnLogger.accept("读取 TCC 节点牌子失败，这次建图不含 TCC 节点: " + ex);
      return List.of();
    }
  }
}
