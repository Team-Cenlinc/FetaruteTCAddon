package org.fetarute.fetaruteTCAddon.integration.tcc;

import com.bergerkiller.bukkit.coasters.TCCoasters;
import com.bergerkiller.bukkit.coasters.tracks.TrackCoaster;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.common.bases.IntVector3;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;

/** 列出挂着牌子的 TCC 节点所在的轨道方块。本类直接引用 TCC API，只能在 TCCoasters 已启用时调用。 */
public final class TccNodeSignRails {

  private TccNodeSignRails() {}

  /**
   * @param plugin 已启用的 TCCoasters
   * @param world 世界
   * @return 挂着牌子的节点所在的轨道方块，同一格只列一次
   */
  public static List<RailBlockPos> of(Plugin plugin, World world) {
    if (!(plugin instanceof TCCoasters coasters)) {
      throw new IllegalArgumentException("轨道来源不是 TCCoasters");
    }
    Set<RailBlockPos> rails = new LinkedHashSet<>();
    for (TrackCoaster coaster : coasters.getCoasterWorld(world).getTracks().getCoasters()) {
      for (TrackNode node : coaster.getNodes()) {
        if (node.getSigns().length > 0) {
          IntVector3 rail = node.getRailBlock(true);
          rails.add(new RailBlockPos(rail.x, rail.y, rail.z));
        }
      }
    }
    return List.copyOf(rails);
  }
}
