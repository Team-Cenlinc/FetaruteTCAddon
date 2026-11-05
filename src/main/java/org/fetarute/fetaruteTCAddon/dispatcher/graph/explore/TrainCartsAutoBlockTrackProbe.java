package org.fetarute.fetaruteTCAddon.dispatcher.graph.explore;

import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.rails.type.RailType;
import java.util.Objects;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockTrackProbe;
import org.fetarute.fetaruteTCAddon.integration.tcc.TccTrackAnimationSafety;

/**
 * 用 TrainCarts 的轨道接口判断能否放自动闭塞点。
 *
 * <p>只认 TCC 轨道：按轨道类型的类名判断，没装 TCC 时自然一个点都不放。道岔与牌子用 TrainCarts 的通用接口判断，TCC 的虚拟牌子同样会出现在 {@link
 * RailPiece#signs()} 里。动画检查隔离在可选集成中，避免为几何会变化的轨道生成固定闭塞边界。
 */
public final class TrainCartsAutoBlockTrackProbe implements AutoBlockTrackProbe {

  /** TCC 注册给 TrainCarts 的轨道类型。 */
  static final String TCC_RAIL_TYPE = "com.bergerkiller.bukkit.coasters.CoasterRailType";

  private final TrainCartsRailBlockAccess access;

  public TrainCartsAutoBlockTrackProbe(TrainCartsRailBlockAccess access) {
    this.access = Objects.requireNonNull(access, "access");
  }

  @Override
  public boolean eligible(RailPiece piece) {
    if (piece == null || piece.isNone()) {
      return false;
    }
    if (!isTcc(piece)) {
      return false;
    }
    // 两个以上的出入口就是道岔：道岔段的走向取决于扳向，不能当闭塞边界。
    if (piece.getJunctions().size() > 2) {
      return false;
    }
    if (piece.signs().length != 0) {
      return false;
    }
    try {
      return TccTrackAnimationSafety.isStable(piece);
    } catch (LinkageError | RuntimeException ex) {
      // 可选集成版本不匹配或现场状态不可读时，不能证明闭塞边界稳定。
      return false;
    }
  }

  /** 这段轨道是不是 TCC 轨道。 */
  public static boolean isTcc(RailPiece piece) {
    if (piece == null || piece.isNone()) {
      return false;
    }
    RailType type = piece.type();
    return type != null && TCC_RAIL_TYPE.equals(type.getClass().getName());
  }

  @Override
  public boolean resolvesUniquely(RailBlockPos anchorBlock, RailBlockPos pieceRail) {
    Objects.requireNonNull(pieceRail, "pieceRail");
    return access.uniqueRailAtPosition(anchorBlock).filter(pieceRail::equals).isPresent();
  }
}
