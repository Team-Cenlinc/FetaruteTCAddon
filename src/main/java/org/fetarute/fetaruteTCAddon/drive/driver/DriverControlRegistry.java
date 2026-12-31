package org.fetarute.fetaruteTCAddon.drive.driver;

import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.DriverControlTags;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.ControlAuthority;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverDirective;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverInterrupt;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverSignalPreview;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SectionIndication;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.ShuntingRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SpeedEnvelope;
import org.fetarute.fetaruteTCAddon.drive.guard.GuardLink;

/**
 * 哪些调度列车由驾驶员控制，哪些车上有车掌。
 *
 * <p>以列车属性对象的身份为准（改名、同一编组过门都不受影响）；属性对象被换掉时，按车名找到绑定、再核对列车标签里的驾驶员一致后重新挂上。
 * 标签存在但这里没有绑定的车一律按自动运行处理。车掌只在内存里登记（不写标签），属性对象被换掉时按车名找回。只在服务器主线程调用。
 */
public final class DriverControlRegistry implements ControlAuthority {

  // 登记控制权时一次绑定两个实际判定，避免首次解析岗位类和 Paper 重映射落在双区续权帧。
  // 只绑定方法，不保存任何车的控制状态。
  private static final Predicate<DriverLink> MANUAL = DriverLink::controlsPhysically;
  private static final Predicate<GuardLink> GUARD_HOLD = GuardLink::holdsTrain;

  /** 调度层的停车、销毁要求与交还请求由驾驶会话处理。 */
  public interface Handler {
    void onInterrupt(DriverLink link, DriverInterrupt interrupt);

    void onHandbackRequested(DriverLink link, String reason);
  }

  private static final Handler NO_HANDLER =
      new Handler() {
        @Override
        public void onInterrupt(DriverLink link, DriverInterrupt interrupt) {}

        @Override
        public void onHandbackRequested(DriverLink link, String reason) {}
      };

  private final Map<TrainProperties, DriverLink> byProperties = new IdentityHashMap<>();
  private final Map<String, DriverLink> byName = new HashMap<>();
  private final Map<TrainProperties, GuardLink> guardsByProperties = new IdentityHashMap<>();
  private final Map<String, GuardLink> guardsByName = new HashMap<>();
  private Handler handler = NO_HANDLER;
  private long atoConfirmTicks = 300L;
  private Predicate<String> awaitingDriver = trainName -> false;
  private volatile Predicate<String> platformHold = trainName -> false;

  public void setHandler(Handler handler) {
    this.handler = handler == null ? NO_HANDLER : handler;
  }

  /** 把列车交给驾驶员，并写入驾驶员标签。 */
  public void bind(TrainProperties properties, DriverLink link) {
    Objects.requireNonNull(properties, "properties");
    Objects.requireNonNull(link, "link");
    link.rebind(properties);
    byProperties.put(properties, link);
    byName.put(link.trainName(), link);
    DriverControlTags.write(properties, link.playerId());
  }

  /** 解除绑定并清掉驾驶员标签。 */
  public void unbind(DriverLink link) {
    if (link == null) {
      return;
    }
    byProperties.values().removeIf(existing -> existing == link);
    byName.remove(link.trainName(), link);
    TrainProperties properties = link.properties();
    if (properties != null) {
      DriverControlTags.clear(properties);
    }
  }

  /** 这列车的控制链路；没有绑定时为空。 */
  public Optional<DriverLink> linkOf(TrainProperties properties) {
    return Optional.ofNullable(resolve(properties));
  }

  @Override
  public boolean holdsForSection(TrainProperties properties) {
    var link = byProperties.get(properties);
    return link != null
        && MANUAL.test(link)
        && link.section().filter(SectionIndication::prohibitsMovement).isPresent();
  }

  /** 车掌或站台扣车的车辆不得通过驾驶员身份加入共享。 */
  public Optional<DriverLink> sectionDriver(TrainProperties properties) {
    if (ShuntingRegistry.isShunting(properties.getTrainName())
        || platformHeld(properties.getTrainName())
        || guardOf(properties).filter(GUARD_HOLD).isPresent()) {
      return Optional.empty();
    }
    // 普通驾驶允许凭车名与标签重绑。共享期必须持有当前实体的直接登记。
    return Optional.ofNullable(byProperties.get(properties));
  }

  /** 全部控制链路。 */
  public List<DriverLink> links() {
    return new ArrayList<>(byName.values());
  }

  public boolean isEmpty() {
    return byName.isEmpty();
  }

  /** 让车掌上岗：这列车的车门归他。 */
  public void bindGuard(TrainProperties properties, GuardLink guard) {
    Objects.requireNonNull(properties, "properties");
    Objects.requireNonNull(guard, "guard");
    guard.rebind(properties);
    guardsByProperties.put(properties, guard);
    guardsByName.put(guard.trainName(), guard);
    // 停站中途上岗：站台已把这一站交给了人工驾驶的驾驶员，车门此刻起归车掌，还没开门的这一站一并交给车掌；
    // 否则驾驶员开不了门、车掌也没有这一站可做，只能等站台兜底接手。已经开过门的（停站、关门、等发车）不交：
    // 车掌没做这一站的作业，不算他做过的站（与自动运行的车停站中途上岗只在关门前交车门同一口径）。
    DriverLink driver = resolve(properties);
    if (driver != null && guard.stationStop().isEmpty()) {
      driver
          .stationStop()
          .filter(stop -> !stop.phase().doorsOpened())
          .ifPresent(guard::beginStationStop);
    }
  }

  /** 车掌离岗。 */
  public void unbindGuard(GuardLink guard) {
    if (guard == null) {
      return;
    }
    guardsByProperties.values().removeIf(existing -> existing == guard);
    guardsByName.remove(guard.trainName(), guard);
  }

  /** 这列车上的车掌；没有时为空。 */
  public Optional<GuardLink> guardOf(TrainProperties properties) {
    return Optional.ofNullable(resolveGuard(properties));
  }

  /** 按车名找车掌（调度改名后按列车属性上的当前车名也认）。 */
  public Optional<GuardLink> guardOfName(String trainName) {
    if (trainName == null || guardsByName.isEmpty()) {
      return Optional.empty();
    }
    GuardLink guard = guardsByName.get(trainName);
    // 绑定时的车名只在那列车还叫这个名字时才算数：改名后别的车再用这个名字，不能把车掌挂过去。
    if (guard != null && trainName.equals(guard.currentTrainName())) {
      return Optional.of(guard);
    }
    for (GuardLink candidate : guardsByName.values()) {
      TrainProperties properties = candidate.properties();
      if (properties != null && trainName.equals(properties.getTrainName())) {
        return Optional.of(candidate);
      }
    }
    return Optional.empty();
  }

  private GuardLink resolveGuard(TrainProperties properties) {
    if (properties == null || guardsByName.isEmpty()) {
      return null;
    }
    GuardLink guard = guardsByProperties.get(properties);
    if (guard != null) {
      return guard;
    }
    GuardLink found = guardOfName(properties.getTrainName()).orElse(null);
    if (found == null) {
      return null;
    }
    // 属性对象被换掉了（例如区块重载）：按车名找回后重新挂上。
    guardsByProperties.values().removeIf(existing -> existing == found);
    guardsByProperties.put(properties, found);
    found.rebind(properties);
    return found;
  }

  @Override
  public boolean guardOperatesDoors(TrainProperties properties) {
    return resolveGuard(properties) != null;
  }

  /**
   * 驾驶员这一站的车门归不归车掌：车上有车掌，且这一站交给了车掌；驾驶员没有在停的站时只看车上有没有车掌。
   *
   * <p>车掌在驾驶员已开过门之后才上岗时这一站不交给车掌（{@link #bindGuard}），车门仍归驾驶员：驾驶员照常开关门、回报车门，下一站起归车掌。
   *
   * @param driverStop 驾驶员此刻在停的站；没有时为 {@code null}
   */
  public boolean guardOperatesDoorsAt(TrainProperties properties, DriverStationStop driverStop) {
    GuardLink guard = resolveGuard(properties);
    return guard != null
        && (driverStop == null
            || guard.stationStop().filter(stop -> stop == driverStop).isPresent());
  }

  @Override
  public boolean holdForGuard(TrainProperties properties, boolean exitOpen) {
    GuardLink guard = resolveGuard(properties);
    return guard != null && guard.holdDeparture(exitOpen);
  }

  private DriverLink resolve(TrainProperties properties) {
    if (properties == null || byName.isEmpty()) {
      return null;
    }
    DriverLink link = byProperties.get(properties);
    if (link != null) {
      return link;
    }
    String name = properties.getTrainName();
    link = name == null ? null : byName.get(name);
    if (link == null) {
      return null;
    }
    DriverLink found = link;
    if (DriverControlTags.driver(properties).filter(found.playerId()::equals).isEmpty()) {
      return null;
    }
    // 属性对象被换掉了（例如区块重载）：按车名与驾驶员标签确认后重新挂上。
    byProperties.values().removeIf(existing -> existing == found);
    byProperties.put(properties, found);
    found.rebind(properties);
    return found;
  }

  @Override
  public boolean isDriverControlled(TrainProperties properties) {
    DriverLink link = resolve(properties);
    // 车掌扣着：拉下了紧急停车（车停住后不替它起步，直到车掌解除或到时限），或终点站折返等车掌换到车尾端。
    GuardLink guard = resolveGuard(properties);
    if (guard != null && GUARD_HOLD.test(guard)) {
      return true;
    }
    // 站长按下站台紧急停车扣着的车：停住后同样不替它起步，直到站长解除或到时限。
    if (properties != null && platformHeld(properties.getTrainName())) {
      return true;
    }
    if (link != null) {
      return link.controlsPhysically() || link.cabHold();
    }
    // 停着等驾驶员上车接班的车：调度照常给许可，但任何发车路径都不替它起步；驾驶员上车后由他开走，
    // 等到时限由驾驶侧放行并强制刷新一次信号，交回自动运行。
    return properties != null && awaitingDriver(properties.getTrainName());
  }

  /** 人工驾驶的驾驶员亲手开关车门；车上有车掌时车门归车掌。 */
  @Override
  public boolean driverOperatesDoors(TrainProperties properties) {
    DriverLink link = resolve(properties);
    return link != null && link.controlsPhysically() && resolveGuard(properties) == null;
  }

  @Override
  public boolean isDriverControlledName(String trainName) {
    DriverLink link = byCurrentName(trainName);
    return (link != null && (link.controlsPhysically() || link.cabHold()))
        || guardOfName(trainName).filter(GUARD_HOLD).isPresent()
        || platformHeld(trainName);
  }

  @Override
  public boolean hasDriver(String trainName) {
    return byCurrentName(trainName) != null;
  }

  @Override
  public boolean awaitingTurnback(String trainName) {
    DriverLink link = byCurrentName(trainName);
    if (link != null) {
      return link.turnbackPending();
    }
    return guardOfName(trainName).map(GuardLink::turnbackPending).orElse(false);
  }

  /** 按车名找链路；调度改名（例如终点待命复用）后按列车属性上的当前车名也认。 */
  private DriverLink byCurrentName(String trainName) {
    if (trainName == null || byName.isEmpty()) {
      return null;
    }
    DriverLink link = byName.get(trainName);
    if (link != null) {
      return link;
    }
    for (DriverLink candidate : byName.values()) {
      TrainProperties properties = candidate.properties();
      if (properties != null && trainName.equals(properties.getTrainName())) {
        return candidate;
      }
    }
    return null;
  }

  @Override
  public boolean holdDeparture(TrainProperties properties) {
    DriverLink link = resolve(properties);
    return link != null && link.holdDeparture(atoConfirmTicks);
  }

  /** 哪些列车被站台紧急停车扣着（按车名）；{@code null} 恢复为没有。判定出错时不扣。 */
  public void setPlatformHold(Predicate<String> held) {
    this.platformHold = held == null ? trainName -> false : held;
  }

  private boolean platformHeld(String trainName) {
    try {
      return trainName != null && platformHold.test(trainName);
    } catch (RuntimeException ex) {
      return false;
    }
  }

  /** 哪些列车正停着等驾驶员接班（按车名）。 */
  public void setAwaitingDriver(Predicate<String> awaiting) {
    this.awaitingDriver = awaiting == null ? trainName -> false : awaiting;
  }

  @Override
  public boolean takeTurnback(TrainProperties properties) {
    DriverLink link = resolve(properties);
    if (link != null) {
      return link.takeTurnback();
    }
    // 只有车掌的列车：放行那一拍同样只调头，等车掌换到车尾端再交回自动运行发车。
    GuardLink guard = resolveGuard(properties);
    return guard != null && guard.takeTurnback();
  }

  @Override
  public boolean awaitingDriver(String trainName) {
    return trainName != null && awaitingDriver.test(trainName);
  }

  /** ATO 下等驾驶员确认发车的上限（tick）。 */
  public void setAtoConfirmTicks(long ticks) {
    this.atoConfirmTicks = Math.max(0L, ticks);
  }

  @Override
  public Optional<DriverSignalPreview> driverPreview(TrainProperties properties) {
    return linkOf(properties).filter(MANUAL).map(DriverLink::signalPreview);
  }

  @Override
  public boolean needsAtoCurve(TrainProperties properties) {
    DriverLink link = byProperties.get(properties);
    return link != null && !link.controlsPhysically() && link.trackingFollowing();
  }

  @Override
  public void observeAtoCurve(
      TrainProperties properties,
      double limitBps,
      double accelBps2,
      SpeedEnvelope envelope,
      int ttlTicks) {
    DriverLink link = byProperties.get(properties);
    if (link != null && !link.controlsPhysically() && link.trackingFollowing()) {
      link.observeAtoCurve(limitBps, accelBps2, envelope, ttlTicks);
    }
  }

  @Override
  public void publish(TrainProperties properties, DriverDirective directive) {
    DriverLink link = resolve(properties);
    if (link != null && directive != null) {
      link.acceptDirective(directive);
    }
  }

  @Override
  public void interrupt(TrainProperties properties, DriverInterrupt interrupt) {
    DriverLink link = resolve(properties);
    if (link != null && interrupt != null) {
      handler.onInterrupt(link, interrupt);
    }
  }

  @Override
  public void stationStopStarted(TrainProperties properties) {
    DriverLink link = resolve(properties);
    if (link != null) {
      link.stationStopStarted();
    }
  }

  /** 站台交出停站：交给控车的驾驶员（ATO 驾驶员不接，停站与车门由站台或车掌负责）与车上的车掌。 */
  @Override
  public void beginStationStop(TrainProperties properties, DriverStationStop stop) {
    if (stop == null) {
      return;
    }
    DriverLink link = resolve(properties);
    if (link != null && (link.controlsPhysically() || link.cabHold())) {
      link.beginStationStop(stop);
    }
    GuardLink guard = resolveGuard(properties);
    if (guard != null) {
      guard.beginStationStop(stop);
    }
  }

  @Override
  public void requestHandback(String trainName, String reason) {
    DriverLink link = byCurrentName(trainName);
    if (link != null) {
      handler.onHandbackRequested(link, reason);
    }
  }
}
