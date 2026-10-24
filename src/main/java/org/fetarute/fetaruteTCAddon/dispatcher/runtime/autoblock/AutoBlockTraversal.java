package org.fetarute.fetaruteTCAddon.dispatcher.runtime.autoblock;

import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import com.bergerkiller.bukkit.tc.controller.components.RailState;
import com.bergerkiller.bukkit.tc.utils.TrackWalkingPoint;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;

/**
 * 证明相邻车头样本间的实际轨道路径，跨段时只在状态副本上重走 TrainCarts 轨道。
 *
 * <p>同段直接比较唯一里程；跨段尝试两个走向，且仅接受一个能在距离和段数预算内到达当前样本的走向。不会用空间邻近推断连接，也不执行牌子或列车动作。
 */
final class AutoBlockTraversal {

  /** 防止零长度段或极密轨道耗尽主线程；达到预算即保守跳过本 tick。 */
  private static final int MAX_PIECES = 64;

  private AutoBlockTraversal() {}

  /** 已唯一定位的一个采样；state 必须是采样时克隆的状态，不能随下一 tick 改写。 */
  record Sample(RailPath path, RailBlockPos rail, double distance, RailState state) {}

  /** 一条已证实经过的路径切片，before 表示从上一 tick 起累计的行进距离。 */
  record Passage(RailPath path, RailBlockPos rail, double from, double to, double before) {}

  /** 两样本之间的连续路径；无法证明唯一走向、坐标跳变或轨道改变时返回空。 */
  static Optional<List<Passage>> between(Sample previous, Sample current) {
    if (previous.rail.equals(current.rail)) {
      if (!previous.path.equals(current.path)) {
        return Optional.empty();
      }
      double step = Math.abs(current.distance - previous.distance);
      return step > 0.0 && step <= AutoBlockCrossing.MAX_STEP_BLOCKS
          ? Optional.of(
              List.of(
                  new Passage(
                      previous.path, previous.rail, previous.distance, current.distance, 0)))
          : Optional.empty();
    }
    Optional<List<Passage>> forward = walk(previous, current, previous.state);
    Optional<List<Passage>> backward =
        walk(previous, current, previous.state.cloneAndInvertMotion());
    // 两个方向都能到达时无法仅凭 tick 端点证明真实行进方向。
    return forward.isPresent() == backward.isPresent()
        ? Optional.empty()
        : forward.isPresent() ? forward : backward;
  }

  private static Optional<List<Passage>> walk(Sample previous, Sample current, RailState start) {
    TrackWalkingPoint walker = new TrackWalkingPoint(start);
    walker.skipFirst();
    walker.setLoopFilter(true);
    if (!previous.path.equals(walker.currentRailPath)
        || !previous.rail.equals(rail(walker.state))) {
      return Optional.empty();
    }
    List<Passage> passages = new ArrayList<>();
    double traveled = 0.0;
    for (int index = 0; index < MAX_PIECES; index++) {
      RailPath path = walker.currentRailPath;
      RailBlockPos rail = rail(walker.state);
      OptionalDouble location =
          AutoBlockCrossing.locate(path, rail, walker.state.positionLocation().toVector());
      if (location.isEmpty()) {
        return Optional.empty();
      }
      double from = location.getAsDouble();
      RailState end = walker.state.clone();
      double moved = path.move(end, AutoBlockCrossing.MAX_STEP_BLOCKS + 1.0);
      OptionalDouble endpoint =
          AutoBlockCrossing.locate(path, rail, end.positionLocation().toVector());
      if (!Double.isFinite(moved) || endpoint.isEmpty()) {
        return Optional.empty();
      }
      double to = endpoint.getAsDouble();
      double targetStep = current.distance - from;
      if (current.rail.equals(rail)
          && current.path.equals(path)
          && ((to >= from && targetStep >= 0 && current.distance <= to)
              || (to <= from && targetStep <= 0 && current.distance >= to))
          && traveled + Math.abs(targetStep) <= AutoBlockCrossing.MAX_STEP_BLOCKS) {
        passages.add(new Passage(path, rail, from, current.distance, traveled));
        return Optional.of(List.copyOf(passages));
      }
      traveled += Math.abs(to - from);
      if (traveled > AutoBlockCrossing.MAX_STEP_BLOCKS || !canAdvance(end)) {
        return Optional.empty();
      }
      passages.add(new Passage(path, rail, from, to, traveled - Math.abs(to - from)));
      if (!walker.moveFull()
          || !Double.isFinite(walker.movedTotal)
          || walker.movedTotal > AutoBlockCrossing.MAX_STEP_BLOCKS
          || Math.abs(walker.movedTotal - traveled) > 1.0e-4) {
        // TC 的 smallAdvance 只改变浮点尾数；不能把真实坐标跳跃当作连续路径。
        return Optional.empty();
      }
    }
    return Optional.empty();
  }

  /** 仅进入已经加载的区块；检查的位置与 TC 切换轨道前的 smallAdvance 一致。 */
  private static boolean canAdvance(RailState end) {
    RailPath.Position next = end.position().clone();
    next.smallAdvance();
    World world = end.railWorld();
    return world != null
        && world.isChunkLoaded(
            ((int) Math.floor(next.posX)) >> 4, ((int) Math.floor(next.posZ)) >> 4);
  }

  private static RailBlockPos rail(RailState state) {
    Block block = state.railBlock();
    return new RailBlockPos(block.getX(), block.getY(), block.getZ());
  }
}
