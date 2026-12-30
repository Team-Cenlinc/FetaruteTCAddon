package org.fetarute.fetaruteTCAddon.dispatcher.graph.explore;

import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.rails.type.RailType;
import com.bergerkiller.bukkit.tc.rails.type.RailTypeRegular;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Rail;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockShortfall;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockTrackProbe;
import org.fetarute.fetaruteTCAddon.integration.tcc.TccTrackAnimationSafety;

/**
 * 用 TrainCarts 的轨道接口判断能否放自动闭塞点。
 *
 * <p>普通平轨按实际轨形与侧线识别，TC 给它列出的四个可扳方向不代表实际有四股轨道。TCC 另验连接和动画。两者均避开牌子和非唯一锚点。
 */
public final class TrainCartsAutoBlockTrackProbe implements AutoBlockTrackProbe {

  /** TCC 注册给 TrainCarts 的轨道类型。 */
  static final String TCC_RAIL_TYPE = "com.bergerkiller.bukkit.coasters.CoasterRailType";

  private static final List<BlockFace> SIDES =
      List.of(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST);

  private final TrainCartsRailBlockAccess access;

  public TrainCartsAutoBlockTrackProbe(TrainCartsRailBlockAccess access) {
    this.access = Objects.requireNonNull(access, "access");
  }

  @Override
  public Optional<AutoBlockShortfall.Reason> blocker(RailPiece piece) {
    if (regular(piece)) {
      return regularBlocker(piece);
    }
    if (!isTcc(piece)) {
      return Optional.of(AutoBlockShortfall.Reason.UNSUPPORTED);
    }
    // 两个以上的出入口就是道岔：道岔段的走向取决于扳向，不能当闭塞边界。
    if (piece.getJunctions().size() > 2) {
      return Optional.of(AutoBlockShortfall.Reason.JUNCTION);
    }
    if (piece.signs().length != 0) {
      return Optional.of(AutoBlockShortfall.Reason.SIGNED);
    }
    try {
      return TccTrackAnimationSafety.isStable(piece)
          ? Optional.empty()
          : Optional.of(AutoBlockShortfall.Reason.UNSTABLE);
    } catch (LinkageError | RuntimeException ex) {
      // 可选集成版本不匹配或现场状态不可读时，不能证明闭塞边界稳定。
      return Optional.of(AutoBlockShortfall.Reason.UNSTABLE);
    }
  }

  /** 判断普通铁轨及其动力轨等变体，不把其他插件注册的轨道当作原版轨。 */
  public static boolean regular(RailPiece piece) {
    return piece != null && !piece.isNone() && piece.type() instanceof RailTypeRegular;
  }

  /** 只给普通平直轨落点。侧线可能从下层上坡接入，邻列未加载时跳过候选，不在查询中加载区块。 */
  private static Optional<AutoBlockShortfall.Reason> regularBlocker(RailPiece piece) {
    Block block = piece.block();
    if (block == null
        || !(block.getBlockData() instanceof Rail rail)
        || (rail.getShape() != Rail.Shape.NORTH_SOUTH && rail.getShape() != Rail.Shape.EAST_WEST)) {
      return Optional.of(AutoBlockShortfall.Reason.UNSUPPORTED);
    }
    var world = block.getWorld();
    for (var face : SIDES) {
      if (connects(rail.getShape(), face)) {
        continue;
      }
      int x = block.getX() + face.getModX();
      int z = block.getZ() + face.getModZ();
      if (!world.isChunkLoaded(x >> 4, z >> 4)) {
        return Optional.of(AutoBlockShortfall.Reason.ANCHOR_AMBIGUOUS);
      }
      for (int dy = -1; dy <= 0; dy++) {
        int y = block.getY() + dy;
        if (y >= world.getMinHeight()
            && world.getBlockAt(x, y, z).getBlockData() instanceof Rail other
            && feeds(rail.getShape(), face, other.getShape(), dy)) {
          return Optional.of(AutoBlockShortfall.Reason.JUNCTION);
        }
      }
    }
    return piece.signs().length == 0
        ? Optional.empty()
        : Optional.of(AutoBlockShortfall.Reason.SIGNED);
  }

  /** 对侧轨高差和坡向作同一判定，平行直轨不会被当成接入支线。 */
  public static boolean feeds(Rail.Shape main, BlockFace side, Rail.Shape other, int dy) {
    if (connects(main, side) || !connects(other, side.getOppositeFace())) {
      return false;
    }
    int height = dy + (other.name().equals("ASCENDING_" + side.getOppositeFace().name()) ? 1 : 0);
    return height == 0 || height == 1 && main.name().startsWith("ASCENDING_");
  }

  /** 指定轨形是否从这一面出入。 */
  public static boolean connects(Rail.Shape shape, BlockFace face) {
    if (!shape.name().startsWith("ASCENDING_")) {
      return shape.name().contains(face.name());
    }
    return shape.name().endsWith(face.name())
        || shape.name().endsWith(face.getOppositeFace().name());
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
