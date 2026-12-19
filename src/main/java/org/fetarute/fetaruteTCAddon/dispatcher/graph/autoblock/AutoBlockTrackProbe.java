package org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock;

import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;

/**
 * 建图时判断轨道能否放自动闭塞点的现场查询。
 *
 * <p>与世界打交道的部分集中在这里，探索器与切分规划只拿结果，便于单测。
 */
public interface AutoBlockTrackProbe {

  /** 不放任何闭塞点，所有轨道都按普通轨道看待。 */
  AutoBlockTrackProbe NONE =
      new AutoBlockTrackProbe() {
        @Override
        public Optional<AutoBlockShortfall.Reason> blocker(RailPiece piece) {
          return Optional.of(AutoBlockShortfall.Reason.NOT_TCC);
        }

        @Override
        public boolean resolvesUniquely(RailBlockPos anchorBlock, RailBlockPos pieceRail) {
          return false;
        }
      };

  /**
   * 这段轨道为什么不能放闭塞点：只认 TCC 轨道，且不是道岔、段上没有任何牌子、几何不会随动画变化。
   *
   * @param piece 行走当前所在的轨道段
   * @return 能放时为空
   */
  Optional<AutoBlockShortfall.Reason> blocker(RailPiece piece);

  /** 这段轨道能否放闭塞点。 */
  default boolean eligible(RailPiece piece) {
    return blocker(piece).isEmpty();
  }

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
