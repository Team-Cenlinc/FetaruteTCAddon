package org.fetarute.fetaruteTCAddon.dispatcher.runtime.control;

import com.bergerkiller.bukkit.tc.Station;
import com.bergerkiller.bukkit.tc.Util;
import com.bergerkiller.bukkit.tc.actions.WaitAction;
import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import com.bergerkiller.bukkit.tc.controller.components.ActionTracker;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import com.bergerkiller.bukkit.tc.utils.TrackWalkingPoint;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.eta.model.SpeedCurve;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsAutoBlockTrackProbe;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StopCurveAction;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainCartsRuntimeHandle;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainConfig;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainConfigResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.StopMarkSign;

/**
 * 自动运行列车的停车对位：沿自动运行的制动曲线开到停车点停下，停稳后停短再前移。AutoStation 停站与区间点 STOP/TERM 共用。
 *
 * <p>停车点是牌子所在轨道的中心（对列车中心），或停车位置标（对车头最前端，只有 AutoStation 用）。不倒车：列车中心已过牌子时就地停住； 量不出距离时才交给 TrainCarts
 * 居中。
 */
public final class AutoStopAligner {

  /** 对位动作之外等停稳的基础上限（tick）。 */
  public static final int STOP_WAIT_TIMEOUT_TICKS = 200;

  /** 停站刹车动作之外，等停稳多留的 tick（实际速度与理想估计的出入）。 */
  private static final int MARK_SETTLE_TICKS = 40;

  /** 按牌子居中时，从第一节车厢中心沿轨道往前找牌子所在轨道的最远距离（格）：压上牌子时它就在车头附近，找不到说明车头已经过了它。 */
  private static final double CENTER_SEARCH_BLOCKS = 32.0;

  /** 从第一节车厢中心沿轨道往前找停车位置标所在轨道的最远距离（格）。 */
  private static final double MARK_SEARCH_BLOCKS = 2.0 * StopMarks.SEARCH_BLOCKS;

  /** 驾驶员停车时连续停稳多少 tick 算停妥。 */
  private static final int DRIVER_STOP_STABLE_TICKS = 1;

  /**
   * 自动运行的车要连续停稳多少 tick、且对位动作都走完了，才算停妥：对位动作还排着时车速慢到某一拍看着像静止，只看一拍会当成停妥、停在停车点前；再多看两拍防信号某一拍的抖动。
   * 多一拍就多一拍停站，不往上加。
   */
  private static final int AUTO_STOP_STABLE_TICKS = 3;

  /** 自动运行的车停妥后离停车点还差多远（格）就前移再停：与驾驶员的“停准”同一档。 */
  public static final double AUTO_REALIGN_SHORT_BLOCKS = StopWindow.DEFAULTS.accurateBlocks();

  /** 停短后最多前移几次；仍到不了（多半被信号挡住）就照原地停妥，不卡在停车点外。 */
  private static final int AUTO_REALIGN_ATTEMPTS = 3;

  /** 车已静止、对位动作却还挂着（调度把限速压到 0 等，动作走不完）：静止这么多 tick 就照常停妥，不等超时。 */
  private static final int AUTO_PENDING_SETTLE_TICKS = 20;

  /** 限速低于这个值（格/tick）时不前移：调度正压着车，前移也走不动。 */
  private static final double MIN_REALIGN_SPEED_LIMIT = 0.001;

  private final Supplier<ConfigManager.ConfigView> config;
  private final Consumer<MinecartGroup> afterLaunch;
  private final Consumer<String> debug;
  private final String label;

  /**
   * @param config 当前配置（取车种加减速与自动运行制动比例）
   * @param afterLaunch 排进对位刹车动作之后的回调（AutoStation 用它下一 tick 重算信号放开压牌限速）
   * @param debug 调试日志
   * @param label 日志前缀（如 {@code AutoStation}、{@code Waypoint}）
   */
  public AutoStopAligner(
      Supplier<ConfigManager.ConfigView> config,
      Consumer<MinecartGroup> afterLaunch,
      Consumer<String> debug,
      String label) {
    this.config = config;
    this.afterLaunch = afterLaunch;
    this.debug = debug;
    this.label = label;
  }

  /** 排进对位刹车动作后不需要回调的对位（区间点停车：对位期间信号 tick 不干预控车）。 */
  public AutoStopAligner(
      Supplier<ConfigManager.ConfigView> config, Consumer<String> debug, String label) {
    this(config, group -> {}, debug, label);
  }

  /**
   * 自动运行对位的结果。
   *
   * @param ticks 开往停车点预计还要多少 tick（等停稳时多留这么久）；按 TrainCarts 居中或就地停住时为 0
   * @param selected 车头对准的停车位置标；按牌子居中时为 {@code null}
   * @param centered 按牌子居中、由停站刹车动作开过去的（停短时可以再前移）
   */
  public record Alignment(int ticks, StopMarks.Selected selected, boolean centered) {

    public Alignment(int ticks, StopMarks.Selected selected) {
      this(ticks, selected, false);
    }

    /** 车头对准的停车位置标；按牌子居中时为 {@code null}。 */
    public StopMarkSign mark() {
      return selected == null ? null : selected.mark().sign();
    }
  }

  /**
   * 列车中心对准牌子：列车中心已过牌子时就地停住（往回开时 TrainCarts 起步那一拍就把整列调头），能沿轨道量出距离时沿制动曲线开过去，量不出时才交给 TrainCarts 居中。
   *
   * @param extraBlocks 多走的距离（停车误差；负为少走）
   */
  public Alignment centerOnSignOrHold(
      SignActionEvent info, MinecartGroup group, double extraBlocks) {
    if (!group.isMoving() && centerPastSign(info, group)) {
      group.getActions().launchReset();
      group.stop();
      return new Alignment(0, null);
    }
    int ticks = centerOnSign(info, group, extraBlocks);
    if (ticks >= 0) {
      return new Alignment(ticks, null, true);
    }
    centerTrain(info);
    return new Alignment(0, null);
  }

  /**
   * 车中心对准牌子：从第一节车厢中心沿轨道量到牌子所在的轨道，加上车中心在第一节车厢之后的距离（相邻车厢中心距离之和的一半）， 沿自动运行的制动曲线开过去停下（{@link
   * #launchHeadBy}）。弯道、TCC 上量的都是沿轨道的距离。第一节车厢已过牌子所在的轨道时 （往前找不到它），按直线投影量过了多少——离得近，直线与沿轨道几乎相同。
   *
   * @param extraBlocks 多走的距离（停车误差；负为少走）
   * @return 预计还要多少 tick；量不出时为 -1（照 TrainCarts 居中）
   */
  public int centerOnSign(SignActionEvent info, MinecartGroup group, double extraBlocks) {
    if (!info.hasRails() || group.isEmpty()) {
      return -1;
    }
    MinecartMember<?> head = group.head();
    double headToSign;
    TrackWalkingPoint walk = new TrackWalkingPoint(head.getRailTracker().getState().clone());
    Location center = info.getCenterLocation();
    // TCC 上牌子事件可能等不到车头到节点就处理（车在进站途中被压停），离节点还有半条连接；车头已过节点时 moveFindRail 不可信
    boolean found =
        TrainCartsAutoBlockTrackProbe.isTcc(info.getRailPiece())
            ? StopAlignment.walkToNodeOnRail(walk, info.getRails())
            : walk.moveFindRail(info.getRails(), CENTER_SEARCH_BLOCKS);
    if (found) {
      // 走到的是牌子所在轨道按进入方向的中心，停短判定看的是按牌子朝向的中心（TCC 等轨道两者可差半格）：按直线补上
      headToSign =
          center == null
              ? walk.movedTotal
              : StopAlignment.alongTrackTo(
                  walk.movedTotal,
                  walk.state.positionLocation().toVector(),
                  walk.state.motionVector(),
                  center.toVector());
    } else {
      double past =
          center == null
              ? Double.NaN
              : StopAlignment.signedOffset(
                  StopAlignment.head(group),
                  center.toVector(),
                  head.getRailTracker().getMotionVector());
      if (!(past >= 0.0) || past > CENTER_SEARCH_BLOCKS) {
        return -1;
      }
      headToSign = -past;
    }
    return launchHeadBy(
        group, headToSign + StopAlignment.bodyLengthBlocks(group) / 2.0 + extraBlocks);
  }

  /**
   * 把车头最前端沿轨道送到标志所在的轨道：从第一节车厢中心沿轨道量到标志，少走半个车体长度（{@link
   * StopAlignment#frontOffsetBlocks}），沿自动运行的制动曲线开过去停下（见 {@link #launchHeadBy}）。
   *
   * @param extraBlocks 多走的距离（停车误差；负为少走）
   * @return 预计还要多少 tick；前方沿轨道找不到这段轨道、或 TCC 上车头已过标志节点时为 -1（不倒车）
   */
  public int launchHeadTo(MinecartGroup group, Block markRail, double extraBlocks) {
    MinecartMember<?> head = group.head();
    TrackWalkingPoint walk = new TrackWalkingPoint(head.getRailTracker().getState().clone());
    // TCC 的一段轨道很长，车头可能已在标志那段轨道上、越过了节点：moveFindRail 这时会顺着路径往前走、还算找到，要看走到的是不是节点（同 centerOnSign）
    boolean found =
        isTccRail(markRail)
            ? StopAlignment.walkToNodeOnRail(walk, markRail, MARK_SEARCH_BLOCKS)
            : walk.moveFindRail(markRail, MARK_SEARCH_BLOCKS);
    if (!found) {
      return -1;
    }
    // 走的是第一节车厢中心到标志的距离；停的是车头最前端，少走半个车体长度。
    return launchHeadBy(
        group, walk.movedTotal - StopAlignment.frontOffsetBlocks(group) + extraBlocks);
  }

  /** 标志所在的轨道是不是 TCC 轨道；读不出时当普通轨道，照旧用 {@code moveFindRail}。 */
  private static boolean isTccRail(Block rail) {
    try {
      return rail != null && TrainCartsAutoBlockTrackProbe.isTcc(RailPiece.create(rail));
    } catch (RuntimeException | LinkageError ex) {
      return false;
    }
  }

  /**
   * 让第一节车厢沿行进方向再走 {@code distance} 格停下：沿自动运行的制动曲线（本车车种的减速度乘舒适比例，与编表、调度控车同一条）刹车，
   * 一段刹到停车点，停车前缓解制动、平稳停住（见 {@link StopCurveAction}）。不交给 TrainCarts 的距离式 launch：它的平均减速度是 {@code
   * v²/(2·距离)}，与车型无关，余下距离短时刹得极急、长时最后几格在原地爬。不倒车：{@code distance} 不为正时就地停住。
   *
   * @return 预计还要多少 tick
   */
  public int launchHeadBy(MinecartGroup group, double distance) {
    MinecartMember<?> head = group.head();
    group.getActions().launchReset();
    if (!(distance > 0.01)) {
      group.stop();
      return 0;
    }
    ConfigManager.ConfigView view = config.get();
    TrainConfig motion = new TrainConfigResolver().resolve(group.getProperties(), view);
    StopCurveAction action =
        new StopCurveAction(
            SpeedCurve.ato(
                motion.accelBps2(),
                motion.decelBps2(),
                view.trainConfigSettings().atoBrakeFraction()),
            motion.decelBps2(),
            distance,
            Util.vecToFace(head.getRailTracker().getMotionVector(), false));
    int ticks =
        action.estimatedTicks(head.getRealSpeedLimited(), group.getProperties().getSpeedLimit());
    head.getActions().addGroupAction(action);
    afterLaunch.accept(group);
    return ticks + MARK_SETTLE_TICKS;
  }

  /** 停短前移：朝同一块停车位置标再开过去；沿轨道前方找不到那段轨道时为空（不倒车、不改按牌子居中）。 */
  public Optional<Alignment> realignToMark(SignActionEvent info, StopMarks.Selected selected) {
    MinecartGroup group = info.getGroup();
    if (group == null || group.isEmpty()) {
      return Optional.empty();
    }
    StopMarks.Mark mark = selected.mark();
    // 修正：照准停车点，不再加停车误差
    int ticks =
        launchHeadTo(
            group,
            info.getWorld().getBlockAt(mark.rail().x(), mark.rail().y(), mark.rail().z()),
            0.0);
    return ticks < 0 ? Optional.empty() : Optional.of(new Alignment(ticks, selected));
  }

  /** 停短前移（按牌子居中）：再量一次车中心到牌子的距离、往前补；量不出时为空。 */
  public Optional<Alignment> realignToCenter(SignActionEvent info) {
    MinecartGroup group = info.getGroup();
    if (group == null || group.isEmpty()) {
      return Optional.empty();
    }
    int ticks = centerOnSign(info, group, 0.0);
    // 0：按车厢中心量已对准或已过牌子（与停短判定的车中心口径在弯道上可能不同），就地停妥，不算前移
    return ticks <= 0 ? Optional.empty() : Optional.of(new Alignment(ticks, null, true));
  }

  /** 列车中心沿此刻的前进方向已越过牌子（见 {@link StopAlignment#centerPastStopPoint}）；量不出时为 false。 */
  public static boolean centerPastSign(SignActionEvent info, MinecartGroup group) {
    return StopAlignment.centerPastStopPoint(centerOffset(info, group));
  }

  /** 车中心离牌子多远：越过为正、未到为负。量不出时为 {@code NaN}。 */
  public static double centerOffset(SignActionEvent info, MinecartGroup group) {
    Location center = info.getCenterLocation();
    if (center == null || center.getWorld() == null || group == null || group.isEmpty()) {
      return Double.NaN;
    }
    return StopAlignment.groupOffset(
        group, center.getWorld().getUID(), center.toVector(), StopAlignment.Reference.CENTER);
  }

  /** 车头离停车位置标多远：越过为正、未到为负；与对位同一块标志、同一口径（车头最前端）。量不出时为 {@code NaN}。 */
  public static double markOffset(
      SignActionEvent info, MinecartGroup group, StopMarks.Selected selected) {
    Location center = info.getCenterLocation();
    if (center == null || center.getWorld() == null || group == null || group.isEmpty()) {
      return Double.NaN;
    }
    return StopAlignment.groupOffset(
        group, center.getWorld().getUID(), selected.mark().point(), StopAlignment.Reference.HEAD);
  }

  /** 交给 TrainCarts 按牌子居中（量不出距离时的兜底）。 */
  public static void centerTrain(SignActionEvent info) {
    Station station = new Station(info);
    info.getGroup().getActions().launchReset();
    station.centerTrain();
  }

  /** 列车或车头还排着对位动作（等待与调度的发车动作以外的动作）：对位途中。 */
  public static boolean stillToMove(MinecartGroup group) {
    if (pendingMove(group.getActions())) {
      return true;
    }
    MinecartMember<?> head = group.isEmpty() ? null : group.head();
    return head != null && pendingMove(head.getActions());
  }

  private static boolean pendingMove(ActionTracker actions) {
    return actions != null
        && actions.getScheduledActions().stream()
            .anyMatch(
                action ->
                    !(action instanceof WaitAction)
                        && !action.hasTag(TrainCartsRuntimeHandle.ACTION_TAG_LAUNCH));
  }

  private static boolean pendingLaunch(ActionTracker actions) {
    return actions != null
        && actions.getScheduledActions().stream()
            .anyMatch(action -> action.hasTag(TrainCartsRuntimeHandle.ACTION_TAG_LAUNCH));
  }

  /** 对位途中排进来的调度发车动作（途中信号变化或重算信号时调度会下发）：对位走完、车停住时清掉，不让它在停站前把车开走。 停站开始后调度本来也会清队列， 这里只是提前到车停住的那一拍。 */
  public void dropStaleLaunches(MinecartGroup group, String trainName) {
    if (stillToMove(group)) {
      return;
    }
    MinecartMember<?> head = group.isEmpty() ? null : group.head();
    if (!pendingLaunch(group.getActions()) && (head == null || !pendingLaunch(head.getActions()))) {
      return;
    }
    group.getActions().clear();
    if (head != null) {
      head.getActions().clear();
    }
    group.stop();
    debug.accept(label + " 清掉对位途中的发车动作: train=" + trainName);
  }

  /** 以这列车与牌子取停妥判定每 tick 的观测。 */
  public Settle.Probe probe(SignActionEvent info, MinecartGroup group, String trainName) {
    return new Settle.Probe() {
      @Override
      public boolean moving() {
        return group.isMoving();
      }

      @Override
      public boolean alignmentPending() {
        return stillToMove(group);
      }

      @Override
      public double speedLimit() {
        return group.getProperties().getSpeedLimit();
      }

      @Override
      public double offset(Alignment alignment) {
        return alignment.selected() != null
            ? markOffset(info, group, alignment.selected())
            : centerOffset(info, group);
      }

      @Override
      public Optional<Alignment> realign(Alignment alignment) {
        return alignment.selected() != null
            ? realignToMark(info, alignment.selected())
            : realignToCenter(info);
      }

      @Override
      public void dropStaleLaunches() {
        AutoStopAligner.this.dropStaleLaunches(group, trainName);
      }
    };
  }

  /** 停妥判定这一 tick 的结果。 */
  public enum Step {
    /** 还在对位或还没停稳。 */
    WAITING,
    /** 停短了，已朝停车点再开过去。 */
    REALIGNED,
    /** 停妥。 */
    SETTLED,
    /** 等停稳超时。 */
    TIMED_OUT
  }

  /**
   * 车头还没到节点时不算停妥：TCC 牌子等不到车头到节点（车在进站途中被压停）时也会处理，车站这时开门车还在区间里。区间点就地停下即可，不需要它。
   *
   * <p>可以走了却停着时再开过去，走不了时一直等，等太久（{@link StopAlignment#shortOfSign}）才放弃。
   */
  public interface NodeHold {

    /**
     * @return 车头沿轨道到节点还有多远（格）；已到或已过为 0
     */
    double headToNode();

    /** 只在车头确实欠标时查询。禁动、硬停车和有实际阻塞者的停车不能靠等待超时解除。 */
    default boolean approachBlocked() {
      return false;
    }

    /**
     * 等太久还没到：只调一次，之后照常算停妥。
     *
     * @param headToNode 此刻还差多远（格）
     */
    void gaveUp(double headToNode);
  }

  /**
   * 停妥判定：每 tick 调一次 {@link #tick}，直到 {@link Step#SETTLED} 或 {@link Step#TIMED_OUT}。
   *
   * <p>自动运行的车要连续停稳几拍、对位动作走完（或静止够久）才算停妥，停短时朝同一停车点再开过去；驾驶员停车只看停稳一拍和驾驶员是否已停准。
   */
  public static final class Settle {

    /** 每 tick 的观测与对位动作，与 TrainCarts 解耦以便单测。 */
    public interface Probe {
      boolean moving();

      boolean alignmentPending();

      double speedLimit();

      /** 离停车点多远：越过为正、未到为负。 */
      double offset(Alignment alignment);

      /** 朝同一停车点再开过去；开不了时为空。 */
      Optional<Alignment> realign(Alignment alignment);

      void dropStaleLaunches();
    }

    private final NodeHold nodeHold;
    private Alignment alignment;
    private int timeoutTicks;
    private int waitedTicks;
    private int stoppedTicks;
    private int pendingStillTicks;
    private int realignAttempts;
    private boolean gaveUpOnNode;
    private int lastBlockedTick;
    private double lastOffset = Double.NaN;

    /**
     * @param alignment 首次对位；驾驶员停车时为 {@code null}
     * @param timeoutTicks 等停稳的上限
     */
    public Settle(Alignment alignment, int timeoutTicks) {
      this(alignment, timeoutTicks, null);
    }

    /**
     * @param alignment 首次对位；驾驶员停车时为 {@code null}
     * @param timeoutTicks 等停稳的上限
     * @param nodeHold 车头没到节点时不算停妥；不需要时为 {@code null}
     */
    public Settle(Alignment alignment, int timeoutTicks, NodeHold nodeHold) {
      this.alignment = alignment;
      this.timeoutTicks = timeoutTicks;
      this.nodeHold = nodeHold;
    }

    /** 中途改按自动运行对位（驾驶员交还）：从此刻重新计等停稳的上限。 */
    public void restart(Alignment alignment) {
      this.alignment = alignment;
      this.timeoutTicks = waitedTicks + STOP_WAIT_TIMEOUT_TICKS + alignment.ticks();
    }

    /**
     * @param driverStopping 驾驶员在停车
     * @param driverAligned 驾驶员已停准（停得太靠前时为 false，等他前移）；自动运行时传 true
     */
    public Step tick(Probe probe, boolean driverStopping, boolean driverAligned) {
      boolean moving = probe.moving();
      if (!driverStopping && !moving) {
        probe.dropStaleLaunches();
      }
      // 自动运行的车对位动作还没走完时不算停着；静止够久了照样算
      boolean alignmentPending = !driverStopping && probe.alignmentPending();
      pendingStillTicks = !moving && alignmentPending ? pendingStillTicks + 1 : 0;
      if (!moving && (!alignmentPending || pendingStillTicks >= AUTO_PENDING_SETTLE_TICKS)) {
        stoppedTicks++;
        int stable = driverStopping ? DRIVER_STOP_STABLE_TICKS : AUTO_STOP_STABLE_TICKS;
        if (stoppedTicks >= stable && driverAligned) {
          if (!driverStopping && holdShortOfNode(probe)) {
            waitedTicks++;
            return Step.WAITING;
          }
          Optional<Alignment> again = Optional.empty();
          lastOffset = Double.NaN;
          if (!driverStopping
              && realignAttempts < AUTO_REALIGN_ATTEMPTS
              && alignment != null
              && (alignment.selected() != null || alignment.centered())
              && probe.speedLimit() >= MIN_REALIGN_SPEED_LIMIT) {
            lastOffset = probe.offset(alignment);
            if (lastOffset < -AUTO_REALIGN_SHORT_BLOCKS) {
              // 停短了（多半是途中被刹了一下）：朝同一停车点前移再停；开不过去就地停妥，不退回去
              again = probe.realign(alignment);
            }
          }
          if (again.isPresent()) {
            realignAttempts++;
            stoppedTicks = 0;
            pendingStillTicks = 0;
            alignment = again.get();
            timeoutTicks =
                Math.max(timeoutTicks, waitedTicks + STOP_WAIT_TIMEOUT_TICKS + alignment.ticks());
            return Step.REALIGNED;
          }
          return Step.SETTLED;
        }
      } else {
        stoppedTicks = 0;
      }
      waitedTicks++;
      if (waitedTicks < timeoutTicks || (!driverStopping && holdShortOfNode(probe))) {
        return Step.WAITING;
      }
      return Step.TIMED_OUT;
    }

    /**
     * 车头还没到节点时这一拍怎么办，见 {@link NodeHold}。
     *
     * @return 这一拍继续等
     */
    private boolean holdShortOfNode(Probe probe) {
      if (nodeHold == null) {
        return false;
      }
      double headToNode = nodeHold.headToNode();
      boolean blocked =
          headToNode > StopAlignment.SHORT_OF_SIGN_BLOCKS && nodeHold.approachBlocked();
      // 解除扣停后重新给足对位窗口。累计等待仍用于日志，不用它把刚放行的列车直接判到站。
      if (blocked) {
        lastBlockedTick = waitedTicks;
      }
      boolean canMoveOn =
          !blocked
              && alignment != null
              && realignAttempts < AUTO_REALIGN_ATTEMPTS
              && !probe.moving()
              && !probe.alignmentPending()
              && probe.speedLimit() >= MIN_REALIGN_SPEED_LIMIT;
      switch (StopAlignment.shortOfSign(headToNode, waitedTicks - lastBlockedTick, canMoveOn)) {
        case ARRIVED:
          return false;
        case GIVE_UP:
          if (!gaveUpOnNode) {
            gaveUpOnNode = true;
            nodeHold.gaveUp(headToNode);
          }
          return false;
        case MOVE_ON:
          realignAttempts++;
          probe.realign(alignment).ifPresent(next -> alignment = next);
          break;
        case WAIT:
          break;
      }
      stoppedTicks = 0;
      pendingStillTicks = 0;
      timeoutTicks = Math.max(timeoutTicks, waitedTicks + STOP_WAIT_TIMEOUT_TICKS);
      return true;
    }

    /** 最近一次自动对位：停短前移时朝同一块标志、按同一口径量。 */
    public Alignment alignment() {
      return alignment;
    }

    public int waitedTicks() {
      return waitedTicks;
    }

    public int realignAttempts() {
      return realignAttempts;
    }

    /** 最近一次停妥判定量出的离停车点距离；没量时为 {@code NaN}。 */
    public double lastOffset() {
      return lastOffset;
    }
  }
}
