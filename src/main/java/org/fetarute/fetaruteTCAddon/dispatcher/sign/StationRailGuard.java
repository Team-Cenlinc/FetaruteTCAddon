package org.fetarute.fetaruteTCAddon.dispatcher.sign;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import com.bergerkiller.bukkit.tc.events.MemberBlockChangeEvent;
import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import com.bergerkiller.bukkit.tc.rails.RailLookup;
import com.bergerkiller.bukkit.tc.rails.type.RailTypeRegular;
import com.bergerkiller.bukkit.tc.signactions.SignAction;
import com.bergerkiller.bukkit.tc.signactions.SignActionType;
import java.util.Optional;
import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.coupler.StationSignTrigger;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.route.DynamicStopMatcher;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteStopDirectives;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry.RouteProgressEntry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainCartsRuntimeHandle;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopAlignment;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.action.AutoStationSignAction;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.action.DepotSignAction;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.action.WaypointSignAction;

/**
 * 实体轨道进站保护。TC 的列车牌子跟踪和车头换轨回调是两条独立路径。仅当车头确实压到已选的停车股道、且整列跟踪器漏掉对应实体牌时才补走原生
 * GROUP_ENTER。车站下一拍复核，末端库牌当拍复核。无动作 Waypoint PASS 只补车头 MEMBER_ENTER。
 * 回库列检另在车体前端到达已核验的实体牌前交由调度决定是否停车，不合成进牌事件。
 */
public final class StationRailGuard implements Listener {
  private final FetaruteTCAddon plugin;

  public StationRailGuard(FetaruteTCAddon plugin) {
    this.plugin = java.util.Objects.requireNonNull(plugin, "plugin");
  }

  /** 换轨只查固定数量的坐标。库线可能在牌后直接终止，末端回库需在本拍核验。 */
  @EventHandler(priority = EventPriority.MONITOR)
  public void entered(MemberBlockChangeEvent event) {
    Block rail = event.getTo();
    var member = event.getMember();
    if (rail == null
        || rail.equals(event.getFrom())
        || member.isUnloaded()
        || !(member.getRailType() instanceof RailTypeRegular)) {
      return;
    }
    var group = event.getGroup();
    if (group == null || group.isEmpty() || group.head() != member) {
      return;
    }
    try {
      if (tryReturnStop(group, rail)) {
        return;
      }
    } catch (RuntimeException failure) {
      // 即使列检侧的牌或轨道已失效，仍须继续原有的漏牌保护。
      plugin.getLoggerManager().debug("回库对位跳过 rail=" + rail + " error=" + failure);
    }
    var info = plugin.getSignNodeRegistry().guardSignNear(rail);
    if (info.isEmpty()) {
      return;
    }
    var sign = info.get();
    var progress = expected(group, sign.definition());
    if (progress.isEmpty()) {
      return;
    }
    if (sign.definition().nodeType() == NodeType.DEPOT) {
      check(group, member, rail, sign, progress.get());
      return;
    }
    plugin
        .getServer()
        .getScheduler()
        .runTask(plugin, () -> check(group, member, rail, sign, progress.get()));
  }

  /** 只在值守的固定库线上检查车头。实体换轨事件相隔约一格，在库牌前预留这一格的对位窗口。 先用图上的坐标排除远车，再沿轨道核对真实库牌。不能确证时继续原有行车，不模拟进牌事件。 */
  private boolean tryReturnStop(MinecartGroup group, Block rail) {
    var inspector = plugin.getInspectorService();
    if (inspector.isEmpty() || !inspector.get().hasDuties()) {
      return false;
    }
    String dest = group.getProperties().getDestination();
    if (!inspector.get().watchesReturn(dest)) {
      return false;
    }
    NodeId id = NodeId.of(dest);
    var world = rail.getWorld();
    var node =
        plugin
            .getRailGraphService()
            .getSnapshot(world)
            .flatMap(snapshot -> snapshot.graph().findNode(id));
    if (node.isEmpty() || node.get().type() != NodeType.DEPOT) {
      return false;
    }
    var pos = node.get().worldPosition();
    double front = StopAlignment.frontOffsetBlocks(group);
    if (!(front > 0 && Double.isFinite(front))
        || pos.distanceSquared(rail.getLocation().toVector()) > (front + 4) * (front + 4)
        || !world.isChunkLoaded(pos.getBlockX() >> 4, pos.getBlockZ() >> 4)) {
      return false;
    }
    Block sign = world.getBlockAt(pos.getBlockX(), pos.getBlockY(), pos.getBlockZ());
    var definition =
        plugin
            .getSignNodeRegistry()
            .get(sign)
            .filter(d -> d.nodeType() == NodeType.DEPOT && id.equals(d.nodeId()));
    var progress = definition.flatMap(d -> expected(group, d));
    if (progress.isEmpty()) {
      return false;
    }
    var tracked =
        StationSignTrigger.signAt(sign, id)
            .filter(RailLookup.TrackedSign::isRealSign)
            .filter(real -> real.getAction() instanceof DepotSignAction);
    if (tracked.isEmpty() || skipped(group, group.head(), tracked.get())) {
      return false;
    }
    var target = tracked.get().getRail().block();
    if (target == null || !world.isChunkLoaded(target.getX() >> 4, target.getZ() >> 4)) {
      return false;
    }
    var distance = StopAlignment.headToNodeOnRail(group, target);
    if (distance.isEmpty() || !atReturnMark(distance.getAsDouble(), front)) {
      return false;
    }
    var train = new TrainCartsRuntimeHandle(group);
    return !train.hasDriver()
        && plugin
            .getRuntimeDispatchService()
            .filter(runtime -> runtime.returnInspections().tryArrive(train, progress.get(), id))
            .isPresent();
  }

  /** 车体前端尚未过牌，且距牌不超过一次常规换轨的步长和少量采样余量。 */
  static boolean atReturnMark(double centerDistance, double front) {
    double remaining = centerDistance - front;
    return front > 0 && remaining >= 0 && remaining <= 1.25;
  }

  private static boolean skipped(
      MinecartGroup group, MinecartMember<?> head, RailLookup.TrackedSign real) {
    return group.getSignTracker().containsSign(real)
        || head.getSignTracker().containsSign(real)
        || group.getSignTracker().isSkipped(real)
        || head.getSignTracker().isSkipped(real);
  }

  private Optional<RouteProgressEntry> expected(
      MinecartGroup group, SignNodeDefinition definition) {
    NodeId platform = definition.nodeId();
    var properties = group.getProperties();
    // 未声明的区间牌最常见，先比对已下发目标，避免为沿途每块牌读进度、编组标签及交路。
    if (definition.nodeType() == NodeType.WAYPOINT
        && !definition
            .trainCartsDestination()
            .orElse(platform.value())
            .equals(properties.getDestination())) {
      return Optional.empty();
    }
    String name = properties.getTrainName();
    var runtime = plugin.getRuntimeDispatchService();
    var cache = plugin.getRouteDefinitionCache();
    var current = plugin.getRouteProgressRegistry().flatMap(registry -> registry.get(name));
    if (runtime.isEmpty()
        || cache.isEmpty()
        || current.isEmpty()
        || current.get().routeUuid() == null
        || runtime.get().isStartupStationHeld(name)
        || TrainSignBypassListener.carriesBypassTag(properties)) {
      return Optional.empty();
    }
    var progress = current.get();
    var route = cache.get().findById(progress.routeUuid());
    int next = progress.currentIndex() + 1;
    if (route.isEmpty()
        || !progress.routeId().equals(route.get().id())
        || next < 1
        || next >= route.get().waypoints().size()) {
      return Optional.empty();
    }
    var stop = cache.get().findStop(progress.routeId(), next);
    if (stop.isEmpty() || !progress.routeUuid().equals(stop.get().routeId())) {
      return Optional.empty();
    }
    if (definition.nodeType() == NodeType.WAYPOINT) {
      return next + 1 < route.get().waypoints().size()
              && progress.nextTarget().equals(Optional.of(platform))
              && route.get().waypoints().get(next).equals(platform)
              && RouteStopDirectives.plainWaypointPass(stop.get(), platform)
          ? current
          : Optional.empty();
    }
    if (definition.nodeType() == NodeType.DEPOT) {
      // 只补原有明确 DSTY。动态车库的声明占位股道不作凭据，必须与已下发的实际目的地一致。
      return next == route.get().waypoints().size() - 1
              && RouteStopDirectives.target(stop.get(), "DSTY").isPresent()
              && definition
                  .trainCartsDestination()
                  .orElse(platform.value())
                  .equals(properties.getDestination())
              && DynamicStopMatcher.parseDynamicSpec(stop.get())
                  .map(spec -> DynamicStopMatcher.matches(platform, spec))
                  .orElseGet(() -> platform.equals(route.get().waypoints().get(next)))
          ? current
          : Optional.empty();
    }
    if (runtime.get().stationStops().stopSkips().skipped(name, progress.routeUuid(), next)) {
      return Optional.empty();
    }
    return matchesStation(
            stop.get(),
            platform,
            runtime.get().resolveEffectiveWaypointsForEvent(name, route.get()).get(next),
            runtime.get().hasEffectiveNode(name, route.get(), next))
        ? current
        : Optional.empty();
  }

  /** 声明占位节点恰好等于实际股道也必须有选台记录，且选台仍在允许集合内。 */
  static boolean matchesStation(RouteStop stop, NodeId actual, NodeId effective, boolean selected) {
    if (stop.plannedDwellSeconds() <= 0 || !actual.equals(effective)) {
      return false;
    }
    var spec = DynamicStopMatcher.parseDynamicSpec(stop);
    return spec.isEmpty() || (selected && DynamicStopMatcher.matches(actual, spec.get()));
  }

  /** 延迟复核不接管已换编、换线或已进站的车，也不绕过 TC 的跳牌设置。 */
  private void check(
      MinecartGroup group,
      MinecartMember<?> head,
      Block rail,
      SignNodeRegistry.SignNodeInfo info,
      RouteProgressEntry previous) {
    NodeId platform = info.definition().nodeId();
    if (head.isUnloaded()
        || !group.isValid()
        || group.isEmpty()
        || group.head() != head
        || !rail.getWorld().isChunkLoaded(rail.getX() >> 4, rail.getZ() >> 4)
        || expected(group, info.definition()).filter(now -> sameLeg(previous, now)).isEmpty()) {
      return;
    }
    var train = new TrainCartsRuntimeHandle(group);
    if (train.hasDriver()
        || group.getWorld() != rail.getWorld()
        || !(head.getRailType() instanceof RailTypeRegular)) {
      return;
    }
    var position = head.getEntity().getEntity().getLocation();
    if (position.getWorld() != rail.getWorld()
        || position.distanceSquared(rail.getLocation().add(0.5, 0.5, 0.5)) > 16.0) {
      return;
    }
    boolean waypoint = info.definition().nodeType() == NodeType.WAYPOINT;
    if (!rail.getWorld().isChunkLoaded(info.x() >> 4, info.z() >> 4)) {
      if (!waypoint) {
        hold(train, previous, platform);
      }
      return;
    }
    Block sign = rail.getWorld().getBlockAt(info.x(), info.y(), info.z());
    var tracked =
        StationSignTrigger.signAt(sign, platform).filter(RailLookup.TrackedSign::isRealSign);
    if (tracked.isPresent()) {
      var real = tracked.get();
      if (skipped(group, head, real)) {
        return;
      }
      if (waypoint) {
        if (real.getAction() instanceof WaypointSignAction && rail.equals(real.getRail().block())) {
          plugin
              .getLoggerManager()
              .warn(
                  "FTA_WAYPOINT_RAIL_RECOVERY train=" + previous.trainName() + " node=" + platform);
          SignAction.executeAll(new SignActionEvent(real, head), SignActionType.MEMBER_ENTER);
        }
        return;
      }
      boolean depot = info.definition().nodeType() == NodeType.DEPOT;
      if ((depot
              ? real.getAction() instanceof DepotSignAction
              : real.getAction() instanceof AutoStationSignAction)
          && rail.equals(real.getRail().block())) {
        plugin
            .getLoggerManager()
            .warn("FTA_STATION_RAIL_RECOVERY train=" + previous.trainName() + " node=" + platform);
        SignAction.executeAll(new SignActionEvent(real, group), SignActionType.GROUP_ENTER);
        return;
      }
    }
    // 相邻股道也可能查到同一块墙牌，无法确认时不据此制造停站。
    if (!waypoint) {
      hold(train, previous, platform);
    }
  }

  private void hold(TrainCartsRuntimeHandle train, RouteProgressEntry previous, NodeId platform) {
    plugin.getRuntimeDispatchService().ifPresent(dispatch -> dispatch.holdMissingStation(train));
    plugin
        .getLoggerManager()
        .warn("FTA_STATION_RAIL_STOP train=" + previous.trainName() + " node=" + platform);
  }

  static boolean sameLeg(RouteProgressEntry before, RouteProgressEntry after) {
    return before.trainName().equals(after.trainName())
        && before.currentIndex() == after.currentIndex()
        && before.routeUuid() != null
        && before.routeUuid().equals(after.routeUuid())
        && before.routeId().equals(after.routeId());
  }
}
