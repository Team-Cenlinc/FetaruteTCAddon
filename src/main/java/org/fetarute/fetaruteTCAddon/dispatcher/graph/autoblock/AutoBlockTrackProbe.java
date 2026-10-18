package org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock;

import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;

/**
 * 建图时判断轨道能否放自动闭塞点的现场查询。
 *
 * <p>与世界打交道的部分集中在这里，探索器与切分规划只拿结果，便于单测。
 */
public interface AutoBlockTrackProbe {

  /** 不放任何闭塞点。 */
  AutoBlockTrackProbe NONE =
      new AutoBlockTrackProbe() {
        @Override
        public boolean eligible(RailPiece piece) {
          return false;
        }

        @Override
        public boolean resolvesUniquely(RailBlockPos anchorBlock, RailBlockPos pieceRail) {
          return false;
        }
      };

  /**
   * 这段轨道能否放闭塞点：只认 TCC 轨道，且不是道岔、段上没有任何牌子。
   *
   * @param piece 行走当前所在的轨道段
   */
  boolean eligible(RailPiece piece);

  /**
   * 锚点方块按位置反查时是否只落在这一段轨道上。
   *
   * <p>运行时按锚点方块找所属轨道段、再核对车头所在的段；平行股道或交叉轨道穿过同一方块时无法确定归属，不能放点。
   *
   * @param anchorBlock 锚点所在方块
   * @param pieceRail 规划时锚点所在轨道段的轨道方块
   */
  boolean resolvesUniquely(RailBlockPos anchorBlock, RailBlockPos pieceRail);
}
