package org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry;

import java.util.Optional;
import org.bukkit.World;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.integration.tcc.TccTrackGeometryReader;

/** 可选 TCC 集成的加载边界；没有安装 TCC 时也能明确证明方块没有 TCC 几何。 */
public final class RailTrackGeometrySources {
  public static final String NO_TCC = "no-tcc-v1";

  private RailTrackGeometrySources() {}

  /** 主线程读取；不请求区块加载，API 不可用时保留缺证据状态。 */
  public static Optional<String> read(World world, RailFootprintCell cell) {
    try {
      var coasters = org.bukkit.Bukkit.getPluginManager().getPlugin("TCCoasters");
      if (coasters == null) {
        return Optional.of(NO_TCC);
      }
      if (!coasters.isEnabled()) {
        return Optional.empty();
      }
      return Optional.of(TccTrackGeometryReader.read(coasters, world, cell));
    } catch (RuntimeException | LinkageError ex) {
      return Optional.empty();
    }
  }
}
