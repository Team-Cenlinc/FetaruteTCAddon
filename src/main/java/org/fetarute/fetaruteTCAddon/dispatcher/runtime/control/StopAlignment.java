package org.fetarute.fetaruteTCAddon.dispatcher.runtime.control;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import com.bergerkiller.bukkit.tc.properties.CartProperties;
import com.bergerkiller.bukkit.tc.utils.TrackWalkingPoint;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.util.Vector;

/**
 * 驾驶员停车对位：列车中心相对停车点的偏移与停车窗口。
 *
 * <p>停车点与 TrainCarts 对位一致：列车中心停在车站牌子的轨道中心；车站股道上有对应节数的停车位置标时，改为车头最前端（第一节车厢的车体前端）停在标志的轨道中心。
 * 偏移沿列车前进方向量，越过为正、未到为负。
 *
 * <p>停车窗口的大小见 {@link StopWindow}。
 */
public final class StopAlignment {

  /** 用列车的哪个部位对准停车点。 */
  public enum Reference {
    /** 列车中心（车头与车尾的中点），车站牌子的默认对位。 */
    CENTER,
    /** 车头最前端（第一节车厢的车体前端），停车位置标的对位。 */
    HEAD
  }

  /** 停车结果：偏移落在停车窗口的哪一段。 */
  public enum Outcome {
    /** 停准。 */
    ACCURATE,
    /** 可开门。 */
    ACCEPTED,
    /** 停短：须前移。 */
    SHORT,
    /** 停过头，仍可开门。 */
    OVERRUN,
    /** 越过太多：越站，本站不停。 */
    SKIPPED
  }

  /** 按车站牌子居中时认作已经对上的偏移（格）：越过更多就要往回开。 */
  public static final double CENTERED_BLOCKS = 0.01;

  /**
   * 牌子事件在第一节车厢的前轮进入这段轨道时发，车厢中心可能还差这么多格（前轮到车厢中心的距离，车型配置里 wheelDistance 的一半，长车厢可以到二十多格）。
   * 不能太大：车头已离开这段轨道时只往前找这么远，否则环线上会绕一整圈再“找到”它。
   */
  static final double SIGN_LOOKAHEAD_BLOCKS = 32.0;

  /** 走完后离节点不超过这个距离（格）才算走到了节点。 */
  static final double REACHED_NODE_BLOCKS = 1.0;

  /** 车头离车站节点超过这个距离（格）算还没到车站。 */
  static final double SHORT_OF_SIGN_BLOCKS = 2.0;

  /** 车头一直到不了车站时最多等多久（tick），再久就不开门、照常往下走，免得一列车永远卡在这里。 */
  static final int SHORT_OF_SIGN_CEILING_TICKS = 6000;

  /** 车头还没到车站节点时这一拍怎么办。 */
  public enum ShortOfSign {
    /** 已经到了，照常算停妥。 */
    ARRIVED,
    /** 等着：可能被信号压住，或还在往前开。 */
    WAIT,
    /** 可以走了却停着：再开过去。 */
    MOVE_ON,
    /** 等太久了：不开门，照常往下走。 */
    GIVE_UP
  }

  private StopAlignment() {}

  /**
   * 车头还没到车站节点时这一拍怎么办。
   *
   * @param headToSign 车头沿轨道到车站节点还有多远（格）；已到或已过为 0
   * @param waitedTicks 从牌子触发起等了多久
   * @param canMoveOn 限速已放开、列车停着且没有对位动作挂着，还能再开一次
   */
  public static ShortOfSign shortOfSign(double headToSign, int waitedTicks, boolean canMoveOn) {
    if (!(headToSign > SHORT_OF_SIGN_BLOCKS)) {
      return ShortOfSign.ARRIVED;
    }
    if (waitedTicks >= SHORT_OF_SIGN_CEILING_TICKS) {
      return ShortOfSign.GIVE_UP;
    }
    return canMoveOn ? ShortOfSign.MOVE_ON : ShortOfSign.WAIT;
  }

  /**
   * 车头（第一节车厢中心）沿轨道到所在轨道段的节点还有多远。
   *
   * <p>TCC 的一段轨道从前一连接的中点延伸到后一连接的中点，牌子在车头进入这一段时就触发。
   *
   * @param group 列车
   * @param rail 节点所在的轨道方块
   * @return 车头已过节点或已离开这段轨道时为空
   */
  public static OptionalDouble headToNodeOnRail(MinecartGroup group, Block rail) {
    if (group == null || group.isEmpty() || rail == null) {
      return OptionalDouble.empty();
    }
    TrackWalkingPoint walk =
        new TrackWalkingPoint(group.head().getRailTracker().getState().clone());
    return walkToNodeOnRail(walk, rail)
        ? OptionalDouble.of(walk.movedTotal)
        : OptionalDouble.empty();
  }

  /**
   * 把 {@code walk} 沿轨道走到这段轨道上的节点；走过的距离在 {@code walk.movedTotal}。
   *
   * <p>只找眼前这一段：车头已离开这段轨道时不接着往前走，否则环线上会绕一整圈再“找到”它。{@code moveFindRail} 的返回值不能直接用：路程超过上限时它返回
   * false，其实已经走到节点；车头已过节点时它只会越走越远，走完也可能返回 true。所以看走到的是不是节点。
   *
   * @return 走到了节点；车头已过节点或已离开这段轨道时为 false
   */
  public static boolean walkToNodeOnRail(TrackWalkingPoint walk, Block rail) {
    return walkToNodeOnRail(walk, rail, SIGN_LOOKAHEAD_BLOCKS);
  }

  /**
   * 同上，但车头还没到这段轨道时最远往前找 {@code maxBlocks}：给目标本来就可能在远处的调用方（停车位置标）。
   *
   * <p>车头已离开这段轨道时同样会往前找这么远，环线比这短就可能绕回来，与直接用 {@code moveFindRail} 找一样。
   *
   * @param maxBlocks 车头还没到这段轨道时往前找多远（格）
   * @return 走到了节点；车头已过节点或找不到这段轨道时为 false
   */
  public static boolean walkToNodeOnRail(TrackWalkingPoint walk, Block rail, double maxBlocks) {
    return walkToNode(
        new NodeWalk() {
          @Override
          public void findRail(Block target, double maxBlocks) {
            walk.moveFindRail(target, maxBlocks);
          }

          @Override
          public Block railBlock() {
            return walk.state.railBlock();
          }

          @Override
          public double distanceToNode(Block target) {
            return walk.state
                .position()
                .distance(walk.state.railType().getSpawnLocation(target, walk.state.enterFace()));
          }
        },
        rail,
        maxBlocks);
  }

  /** 沿轨道走的那几步：单独成接口，判定逻辑才测得了。 */
  interface NodeWalk {
    /** 走到这段轨道上的节点；路程超限或走过头时停在哪算哪。 */
    void findRail(Block rail, double maxBlocks);

    /**
     * @return 现在所在的轨道方块
     */
    Block railBlock();

    /**
     * 只在已经走到这段轨道上时调用：别的轨道类型不认识这个方块。
     *
     * @return 现在离节点多远（格）
     */
    double distanceToNode(Block rail);
  }

  static boolean walkToNode(NodeWalk walk, Block rail) {
    return walkToNode(walk, rail, SIGN_LOOKAHEAD_BLOCKS);
  }

  static boolean walkToNode(NodeWalk walk, Block rail, double maxBlocks) {
    walk.findRail(rail, maxBlocks);
    return rail.equals(walk.railBlock()) && walk.distanceToNode(rail) <= REACHED_NODE_BLOCKS;
  }

  /**
   * 停着的列车中心沿前进方向已越过车站牌子（{@link #groupOffset} 取列车中心，越过为正）：按牌子居中要往回开。量不出（{@code NaN}）时为 false。
   *
   * <p>TrainCarts 让停着的车往回开时，起步那一拍就把整列调头；车被调度扣着开不动，也会留下反过来的行进方向。
   */
  public static boolean centerPastStopPoint(double centerOffset) {
    return centerOffset > CENTERED_BLOCKS;
  }

  /**
   * 水平面上 {@code center} 相对 {@code stopPoint} 沿 {@code travel} 方向的偏移。
   *
   * @return {@code travel} 水平分量为零时为 {@code NaN}
   */
  public static double signedOffset(Vector center, Vector stopPoint, Vector travel) {
    if (center == null || stopPoint == null || travel == null) {
      return Double.NaN;
    }
    double tx = travel.getX();
    double tz = travel.getZ();
    double length = Math.sqrt(tx * tx + tz * tz);
    if (!(length > 1.0e-6)) {
      return Double.NaN;
    }
    double dx = center.getX() - stopPoint.getX();
    double dz = center.getZ() - stopPoint.getZ();
    return (dx * tx + dz * tz) / length;
  }

  /**
   * 自动运行停车的随机误差（格）：两个均匀随机数之和减 1 再乘上限，三角分布——多数停在停车点附近，越往两边越少，与实车定位停车的误差相近；不偏前也不偏后。
   *
   * @param maxBlocks 误差上限（格）；不为正或非有限时为 0（分毫不差）
   * @param random 随机数源
   * @return 正为多走、负为少走
   */
  public static double stopScatterBlocks(double maxBlocks, java.util.Random random) {
    if (!(maxBlocks > 0.0) || !Double.isFinite(maxBlocks) || random == null) {
      return 0.0;
    }
    return (random.nextDouble() + random.nextDouble() - 1.0) * maxBlocks;
  }

  /** 走到的点与停车点相差超过这么多（格）就不按直线补：走到的不是同一处。 */
  static final double WALK_RESIDUAL_MAX_BLOCKS = 1.0;

  /**
   * 沿轨道走到停车点所在的轨道后，到停车点本身的距离：走到的是这段轨道按列车进入方向的中心，停车点（例如车站牌子按牌子朝向取的中心）在 TCC 等轨道上可能与它差半格，
   * 按直线投影补上这点差，与停短判定量的是同一个点。差得超过 {@link #WALK_RESIDUAL_MAX_BLOCKS}，或量不出方向时不补。
   *
   * @param walkedBlocks 沿轨道走过的距离（格）
   * @param walkEnd 走到的位置
   * @param travel 走到处的行进方向
   * @param stopPoint 停车点
   * @return 沿轨道到停车点的距离（格）
   */
  public static double alongTrackTo(
      double walkedBlocks, Vector walkEnd, Vector travel, Vector stopPoint) {
    double residual = signedOffset(walkEnd, stopPoint, travel);
    return Double.isFinite(residual) && Math.abs(residual) <= WALK_RESIDUAL_MAX_BLOCKS
        ? walkedBlocks - residual
        : walkedBlocks;
  }

  /**
   * 列车（按 {@code reference} 取中心或车头）相对停车点的偏移。列车总是朝车头方向走。
   *
   * <p>沿车身量（见 {@link #positionAlongBody}）：停车点落在车身范围内时按相邻车厢中心连成的折线量，弯道站台上也是沿轨道的距离；
   * 列车中心取车身沿轨道长度的一半处，车头最前端在第一节车厢中心前方半个车体。停车点离车身与两端延长线都太远（停车点在前方远处的弯道上）时，照旧按直线：
   * 列车中心取车头与车尾的中点，前进方向取车尾指向车头，单节车取它的行进方向。
   *
   * @return 不在同一世界或量不出方向时为 {@code NaN}
   */
  public static double groupOffset(
      MinecartGroup group, java.util.UUID worldId, Vector stopPoint, Reference reference) {
    if (group == null || group.isEmpty() || group.getWorld() == null) {
      return Double.NaN;
    }
    if (!group.getWorld().getUID().equals(worldId)) {
      return Double.NaN;
    }
    double alongBody = alongBodyOffset(group, stopPoint, reference);
    if (!Double.isNaN(alongBody)) {
      return alongBody;
    }
    Vector point = reference == Reference.HEAD ? front(group) : center(group);
    return signedOffset(point, stopPoint, travel(group));
  }

  /** 停车点离车身折线（或两端的延长线）超过这么多格就不按车身量：多半是前方远处弯道上的点，延长线已经偏离轨道。 */
  static final double BODY_LATERAL_MAX_BLOCKS = 3.0;

  /** 沿车身量的偏移（见 {@link #groupOffset}）；量不出时为 {@code NaN}。 */
  @SuppressFBWarnings(
      value = "BC_UNCONFIRMED_CAST_OF_RETURN_VALUE",
      justification = "TrainCarts 的 MinecartMember#getEntity 泛型契约保证返回该成员对应的 CommonMinecart")
  private static double alongBodyOffset(
      MinecartGroup group, Vector stopPoint, Reference reference) {
    if (stopPoint == null) {
      return Double.NaN;
    }
    try {
      List<Vector> carts = new ArrayList<>(group.size());
      for (MinecartMember<?> member : group) {
        carts.add(member.getEntity().getLocation().toVector());
      }
      if (carts.isEmpty()) {
        return Double.NaN;
      }
      int last = carts.size() - 1;
      Vector headForward;
      Vector tailBackward = null;
      if (last == 0) {
        headForward = travel(group);
      } else {
        headForward =
            orientedLike(railMotion(group.head()), carts.get(0).clone().subtract(carts.get(1)));
        tailBackward =
            orientedLike(
                railMotion(group.tail()), carts.get(last).clone().subtract(carts.get(last - 1)));
      }
      double position = positionAlongBody(carts, headForward, tailBackward, stopPoint);
      if (Double.isNaN(position)) {
        return Double.NaN;
      }
      double referenceAt =
          reference == Reference.HEAD ? -frontOffsetBlocks(group) : bodyLength(carts) / 2.0;
      return position - referenceAt;
    } catch (RuntimeException ex) {
      return Double.NaN;
    }
  }

  /**
   * 一点沿车身在车头之后多远（格）：第一节车厢中心为 0，往车尾为正，车头前方为负。纯计算。
   *
   * <p>车身内按相邻车厢中心连成的折线量（水平面上找最近的一段，长度按车厢中心之间的实际距离折算，与 {@link #bodyLengthBlocks} 同一口径）； 车头前方沿 {@code
   * headForward}、车尾后方沿 {@code tailBackward} 延长。取离这一点最近的那一处；最近也超过 {@link #BODY_LATERAL_MAX_BLOCKS}
   * 格时量不出。单节车只沿 {@code headForward} 投影。
   *
   * @param carts 各节车厢中心，从车头排起
   * @param headForward 车头处朝前的走向；量不出时为 {@code null}
   * @param tailBackward 车尾处朝后的走向；量不出或单节车时为 {@code null}
   * @return 量不出时为 {@code NaN}
   */
  static double positionAlongBody(
      List<Vector> carts, Vector headForward, Vector tailBackward, Vector point) {
    if (carts == null || carts.isEmpty() || point == null) {
      return Double.NaN;
    }
    Vector head = carts.get(0);
    double[] forward = unitXz(headForward);
    if (carts.size() == 1) {
      if (forward.length == 0) {
        return Double.NaN;
      }
      return -((point.getX() - head.getX()) * forward[0]
          + (point.getZ() - head.getZ()) * forward[1]);
    }
    double[] backward = unitXz(tailBackward);
    if (forward.length == 0 || backward.length == 0) {
      // 两端走向量不出：车头前方、车尾后方的点会被夹到端点上，量出来的距离不对
      return Double.NaN;
    }
    double bestLateral = Double.POSITIVE_INFINITY;
    double bestPosition = Double.NaN;
    double headDx = point.getX() - head.getX();
    double headDz = point.getZ() - head.getZ();
    double ahead = headDx * forward[0] + headDz * forward[1];
    if (ahead >= 0.0) {
      bestLateral = Math.abs(headDx * forward[1] - headDz * forward[0]);
      bestPosition = -ahead;
    }
    double walked = 0.0;
    for (int i = 0; i + 1 < carts.size(); i++) {
      Vector a = carts.get(i);
      Vector b = carts.get(i + 1);
      double sx = b.getX() - a.getX();
      double sz = b.getZ() - a.getZ();
      double spanSquared = sx * sx + sz * sz;
      double length = a.distance(b);
      double t =
          spanSquared < 1.0e-12
              ? 0.0
              : ((point.getX() - a.getX()) * sx + (point.getZ() - a.getZ()) * sz) / spanSquared;
      t = Math.max(0.0, Math.min(1.0, t));
      double lateral =
          Math.hypot(point.getX() - (a.getX() + t * sx), point.getZ() - (a.getZ() + t * sz));
      if (lateral < bestLateral) {
        bestLateral = lateral;
        bestPosition = walked + t * length;
      }
      walked += length;
    }
    Vector tail = carts.get(carts.size() - 1);
    double tailDx = point.getX() - tail.getX();
    double tailDz = point.getZ() - tail.getZ();
    double behind = tailDx * backward[0] + tailDz * backward[1];
    if (behind >= 0.0) {
      double lateral = Math.abs(tailDx * backward[1] - tailDz * backward[0]);
      if (lateral < bestLateral) {
        bestLateral = lateral;
        bestPosition = walked + behind;
      }
    }
    return bestLateral <= BODY_LATERAL_MAX_BLOCKS ? bestPosition : Double.NaN;
  }

  /** 相邻车厢中心的距离之和（格）。 */
  private static double bodyLength(List<Vector> carts) {
    double total = 0.0;
    for (int i = 0; i + 1 < carts.size(); i++) {
      total += carts.get(i).distance(carts.get(i + 1));
    }
    return total;
  }

  /** 水平面上的单位方向 {x, z}；量不出时为空数组。 */
  private static double[] unitXz(Vector direction) {
    if (direction == null) {
      return new double[0];
    }
    double length = Math.hypot(direction.getX(), direction.getZ());
    return length > 1.0e-6
        ? new double[] {direction.getX() / length, direction.getZ() / length}
        : new double[0];
  }

  /**
   * 轨道切线按 {@code hint} 定正反：轨道切线只说明沿哪条线走，正反以 {@code hint}（车厢相对位置、车厢的行进方向）为准。纯计算。
   *
   * @return 切线量不出时为 {@code hint}；{@code hint} 水平分量为零时为 {@code null}
   */
  static Vector orientedLike(Vector tangent, Vector hint) {
    if (hint == null || !(Math.abs(hint.getX()) + Math.abs(hint.getZ()) > 1.0e-9)) {
      return null;
    }
    if (tangent == null || !(Math.abs(tangent.getX()) + Math.abs(tangent.getZ()) > 1.0e-9)) {
      return hint.clone();
    }
    Vector out = tangent.clone();
    return out.getX() * hint.getX() + out.getZ() * hint.getZ() < 0.0 ? out.multiply(-1.0) : out;
  }

  /** 这节车所在轨道的行进切线（TrainCarts 轨道状态的走向）；取不到时为 {@code null}。 */
  private static Vector railMotion(MinecartMember<?> member) {
    try {
      if (member == null || member.getRailTracker() == null) {
        return null;
      }
      Vector motion = member.getRailTracker().getMotionVector();
      return motion == null ? null : motion.clone();
    } catch (RuntimeException ex) {
      return null;
    }
  }

  /** 车头（第一节车厢）的位置。 */
  public static Vector head(MinecartGroup group) {
    return group.head().getEntity().getLocation().toVector();
  }

  /** 车头最前端：第一节车厢的车体前端（车厢中心沿前进方向前推半个车体长度，不含车钩）。 */
  public static Vector front(MinecartGroup group) {
    return front(head(group), travel(group), frontOffsetBlocks(group));
  }

  /** 从第一节车厢中心沿前进方向（只看水平面）前推 {@code aheadBlocks}；量不出方向或不前推时就是车厢中心。 */
  static Vector front(Vector head, Vector travel, double aheadBlocks) {
    if (travel == null || !(aheadBlocks > 0.0)) {
      return head;
    }
    double length = Math.sqrt(travel.getX() * travel.getX() + travel.getZ() * travel.getZ());
    if (!(length > 1.0e-6)) {
      return head;
    }
    return head.clone()
        .add(
            new Vector(
                travel.getX() / length * aheadBlocks, 0.0, travel.getZ() / length * aheadBlocks));
  }

  /** 车头最前端在第一节车厢中心前方多远（格）：车体长度的一半（TrainCarts 附件模型 Physical 里的 cart length）；量不出时为 0。 */
  public static double frontOffsetBlocks(MinecartGroup group) {
    try {
      MinecartMember<?> head = group.head();
      return head == null ? 0.0 : halfCartLength(head.getProperties());
    } catch (RuntimeException ex) {
      return 0.0;
    }
  }

  /** 车厢车体长度的一半（格）；取不到时为 0。 */
  static double halfCartLength(CartProperties properties) {
    if (properties == null || properties.getModel() == null) {
      return 0.0;
    }
    double length = properties.getModel().getCartLength();
    return length > 0.0 ? length / 2.0 : 0.0;
  }

  /** 列车中心：车头与车尾的中点。 */
  public static Vector center(MinecartGroup group) {
    Vector headPos = group.head().getEntity().getLocation().toVector();
    Vector tailPos = group.tail().getEntity().getLocation().toVector();
    return headPos.add(tailPos).multiply(0.5);
  }

  /**
   * 列车前进方向：车尾指向车头；单节车取它所在轨道的行进切线，正反按车厢的行进方向（{@link BlockFace} 只有八个方位，斜向以外的角度会差出去），
   * 切线取不到时就用这个方位。量不出时为 {@code null}。
   */
  public static Vector travel(MinecartGroup group) {
    if (group.size() < 2) {
      BlockFace direction = group.head().getDirection();
      Vector face = direction == null ? null : direction.getDirection();
      Vector along = face == null ? null : orientedLike(railMotion(group.head()), face);
      return along != null ? along : face;
    }
    Vector headPos = group.head().getEntity().getLocation().toVector();
    Vector tailPos = group.tail().getEntity().getLocation().toVector();
    return headPos.subtract(tailPos);
  }

  /** 车身沿轨道的长度（格）：相邻车厢中心的距离之和，弯道上比车头到车尾的直线长；单节车为 0。 */
  public static double bodyLengthBlocks(MinecartGroup group) {
    if (group == null || group.size() < 2) {
      return 0.0;
    }
    double total = 0.0;
    Vector previous = null;
    for (MinecartMember<?> member : group) {
      Vector position = member.getEntity().getLocation().toVector();
      if (previous != null) {
        total += position.distance(previous);
      }
      previous = position;
    }
    return total;
  }

  /** 车头到列车中心的水平距离（格）；单节车为 0。 */
  public static double halfLengthBlocks(MinecartGroup group) {
    if (group == null || group.size() < 2) {
      return 0.0;
    }
    Vector headPos = group.head().getEntity().getLocation().toVector();
    Vector tailPos = group.tail().getEntity().getLocation().toVector();
    double dx = headPos.getX() - tailPos.getX();
    double dz = headPos.getZ() - tailPos.getZ();
    return Math.sqrt(dx * dx + dz * dz) / 2.0;
  }
}
