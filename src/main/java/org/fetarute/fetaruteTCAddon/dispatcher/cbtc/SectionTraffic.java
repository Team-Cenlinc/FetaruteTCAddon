package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import com.bergerkiller.bukkit.tc.properties.CartPropertiesStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import org.bukkit.scheduler.BukkitTask;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchService;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainCartsRuntimeHandle;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SectionIndication;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ClaimRole;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager.MovementOwnership;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverLink;
import org.fetarute.fetaruteTCAddon.drive.session.DriveSessionManager;

/**
 * 与正式占用管理器同寿命，不依赖玩家在线或诊断计时器存活。后台只串行保存不可变的名单。 启动先封锁后水合；任何失败只撤销运动资格。看门狗只在有名单时运行，失联时按车辆 UUID
 * 查找迟加载实体，不扫描全服，不因超时而移除占用。
 */
final class SectionTraffic {
  private final FetaruteTCAddon plugin;
  private final SimpleOccupancyManager ledger;
  private final RuntimeDispatchService runtime;
  private final Consumer<List<SectionRoster>> writeJournal;
  private volatile List<Zone> zones = List.of();
  // 随调度服务一次绑定，首次接管不在监督预算内解析回调。名单变化后仍读取当前区间。
  private final Predicate<String> protectedTrain = name -> gate(name).isPresent();
  private final ToDoubleFunction<String> speedLimit =
      name -> {
        var section = gate(name);
        return section.isPresent() ? section.get().speed(name) : Double.POSITIVE_INFINITY;
      };
  private final Function<String, Optional<NodeId>> followingStop =
      name -> {
        var section = gate(name);
        return section.isPresent() ? section.get().followingStop(name) : Optional.empty();
      };
  private static final LongSupplier CLOCK = System::nanoTime;
  private static final Consumer<Zone> CHECK_ZONE = Zone::check;
  private final Runnable checkZones = () -> zones.forEach(CHECK_ZONE);
  private Optional<BukkitTask> watchdog = Optional.empty();
  private CompletableFuture<Void> storage = CompletableFuture.completedFuture(null);

  /** 会话和控制方式都是准入身份的一部分。只在本次共享存活，不跨重启恢复。 */
  record Cab(DriverLink link, boolean manual) {
    /** 驾驶指示与同拍限速共用一次时效校验。动力学动作在取用时仍重新检查车控模式与监督有效性。 */
    SectionIndication publish(SharedSection gate, String name) {
      var indication = gate.indication(name).orElseThrow();
      link.observeSection(indication, () -> sameMode() && gate.limitsValid());
      return indication;
    }

    boolean sameMode() {
      return link.controlsPhysically() == manual;
    }

    boolean current(DriverLink candidate) {
      return candidate == link && sameMode();
    }

    /** 人驾由驾驶动作保留车辆最高速度，因此 TC 速度上限大于零不代表还有牵引。 等首帧以外，必须已经对同一车头强停过、原驾驶会话仍停稳且持有锁闭指示，才能省略重复强停。 */
    boolean holdsStopped(
        TrainCartsRuntimeHandle handle, DriveSessionManager drive, boolean armed, boolean stopped) {
      return manual
          && (armed || (stopped && link.section().filter(SectionIndication::locked).isPresent()))
          && handle.isValid()
          && !handle.isMoving()
          && handle.properties() == link.properties()
          && handle.hasDriver()
          && drive != null
          && drive.sectionDriver(handle.properties(), !armed).filter(this::current).isPresent();
    }
  }

  SectionTraffic(
      FetaruteTCAddon plugin, SimpleOccupancyManager ledger, RuntimeDispatchService runtime) {
    this.plugin = plugin;
    this.ledger = ledger;
    this.runtime = runtime;
    var journal = new SectionRoster.Journal(plugin.getDataFolder().toPath());
    writeJournal =
        snapshot -> {
          try {
            journal.replace(snapshot);
          } catch (IOException e) {
            throw new UncheckedIOException(e);
          }
        };
    try {
      for (var roster : journal.read()) {
        var zone = new Zone();
        zone.install(new SharedSection(roster, CLOCK), ledger.version());
        plugin
            .getLoggerManager()
            .warn("CBTC 恢复封锁，待重新踏勘 " + roster.nodes() + " " + roster.members().size());
        zone.stopLoaded();
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** 换入和交接均在主线程完成。所有区间使用同一个限速入口、停车看门狗和有序的原子快照。 */
  private void changed(Zone zone) {
    var updated = new ArrayList<>(zones);
    updated.remove(zone);
    if (zone.section.isPresent()) {
      updated.add(zone);
    }
    zones = List.copyOf(updated);
    if (zones.isEmpty()) {
      runtime.setSectionProtection(null, null, null);
      watchdog.ifPresent(BukkitTask::cancel);
      watchdog = Optional.empty();
    } else if (watchdog.isEmpty()) {
      runtime.setSectionProtection(protectedTrain, speedLimit, followingStop);
      watchdog =
          Optional.of(plugin.getServer().getScheduler().runTaskTimer(plugin, checkZones, 1, 1));
    }
  }

  private Optional<SharedSection> gate(String train) {
    for (var zone : zones) {
      var value = zone.section;
      if (value.isPresent() && value.get().coversTrain(train)) {
        return value;
      }
    }
    return Optional.empty();
  }

  /** 登记和交接都由主线程串行提交。上一批必须已成功落盘，禁止失败后用下一份名单覆盖原封锁。 */
  private boolean canPersist() {
    return storage.isDone() && !storage.isCompletedExceptionally();
  }

  /** 服务启动时绑定写入方法，后台只接收不可变名单，不在首拍链接回调或访问现场。 */
  private void persist() {
    if (!canPersist()) {
      throw new IllegalStateException("section-storage");
    }
    var snapshot = new ArrayList<SectionRoster>(zones.size());
    for (var zone : zones) {
      snapshot.add(zone.section.orElseThrow().roster());
    }
    storage =
        CompletableFuture.completedFuture(List.copyOf(snapshot)).thenAcceptAsync(writeJournal);
  }

  /** 确认期间需要先封锁并持久化名单，人工或在岗 ATO 只能从停稳状态加入。 */
  Map<String, Cab> admit(
      MovingAuthority.Batch batch,
      TrainObservations observations,
      TrainObservations.Budget budget) {
    Map<String, Cab> admitted = new HashMap<>();
    for (var grant : batch.grants()) {
      budget.check();
      var handle = observations.handle(grant.train());
      if (!handle.hasDriver()) {
        continue;
      }
      if (handle.isMoving()
          || grant.train().speed() > 0
          || !handle.isValid()
          || !grant.train().name().equals(handle.properties().getTrainName())) {
        throw new IllegalArgumentException("section-moving-driver");
      }
      var link = driver(handle, true);
      admitted.put(grant.train().name(), new Cab(link, link.controlsPhysically()));
    }
    return Map.copyOf(admitted);
  }

  private DriverLink driver(TrainCartsRuntimeHandle handle, boolean joining) {
    return Optional.ofNullable(plugin.getDriveSessionManager())
        .flatMap(drive -> drive.sectionDriver(handle.properties(), joining))
        .orElseThrow(() -> new IllegalArgumentException("section-driver"));
  }

  Optional<SectionIndication> indication(String train) {
    var section = gate(train);
    return section.isPresent() ? section.get().indication(train) : Optional.empty();
  }

  /** 控制台只跳过已实际共用的硬占用。预览和未获批的申请仍按原路径查占。 */
  boolean sharedClaim(String train, OccupancyClaim claim) {
    return gate(train).filter(gate -> gate.sharedClaim(train, claim)).isPresent()
        && ledger.movementOwnership(claim.resource(), train) == MovementOwnership.REQUIRED;
  }

  /** 仅插件停用时等待已经提交的存储任务，禁止在信号循环内等待文件系统。 */
  void finish() {
    try {
      storage.get(3, java.util.concurrent.TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    } catch (java.util.concurrent.ExecutionException
        | java.util.concurrent.TimeoutException failure) {
      plugin.getLoggerManager().warn("CBTC 封锁记录同步失败，重启后需核查原名单 " + failure);
    }
  }

  List<String> protectedNodes() {
    return zones.stream()
        .flatMap(zone -> zone.section.stream())
        .flatMap(g -> g.roster().nodes().stream())
        .toList();
  }

  boolean occupied() {
    return !zones.isEmpty();
  }

  Set<String> followers() {
    var active = zones;
    if (active.isEmpty()) {
      return Set.of();
    }
    var names = new HashSet<String>();
    for (var zone : active) {
      zone.section.ifPresent(s -> names.addAll(s.followers()));
    }
    return Set.copyOf(names);
  }

  String mode() {
    if (!occupied()) {
      return "FIXED";
    }
    return zones.stream().allMatch(Zone::live) ? "SHARING" : "LOCKED";
  }

  /** 重启封锁只能由人工复核同一份名单。新会话不得借用其他区间的确认。 */
  Zone arm(
      SectionRoster proposal,
      SectionPath path,
      long stamp,
      TrainObservations.Budget budget,
      Map<String, Cab> admitted,
      boolean automatic) {
    for (var zone : zones) {
      budget.check();
      var existing = zone.section.orElseThrow();
      if (existing.roster().sameSection(proposal)) {
        if (automatic || existing.active() || zone.armed) {
          throw new IllegalArgumentException("section-recovery");
        }
        zone.arm(proposal, path, stamp, budget, admitted);
        return zone;
      }
    }
    var zone = new Zone();
    zone.arm(proposal, path, stamp, budget, admitted);
    return zone;
  }

  /** 本区的许可、司机与双帧交接相互绑定。撤权不会清理另一段的名单或驾驶限制。 */
  final class Zone {
    private volatile Optional<SharedSection> section = Optional.empty();
    private boolean armed;
    private boolean frontClear;
    private List<TrainCartsRuntimeHandle> supervised = List.of();
    private long waitingFrom = -1;
    private final Map<String, Cab> cabs = new HashMap<>();
    private final Set<UUID> stopped = new HashSet<>();

    boolean live() {
      var gate = section;
      return gate.isPresent() && gate.get().limitsValid();
    }

    private void install(SharedSection next, long stamp) {
      if (!ledger.exchangeSectionFence(stamp, section, Optional.of(next))) {
        throw new IllegalStateException("section-ledger");
      }
      attach(Optional.of(next));
    }

    private void attach(Optional<SharedSection> next) {
      section = next;
      supervised = List.of();
      waitingFrom = -1;
      stopped.clear();
      changed(this);
    }

    private boolean sameControl(TrainCartsRuntimeHandle handle, String name) {
      var cab = cabs.get(name);
      return cab == null
          ? !handle.hasDriver()
          : cab.current(driver(handle, false)) && handle.hasDriver();
    }

    /** 同一主线程批次内发布，任何一帧被撤销后，驾驶动作下次取值直接看到锁闭。 */
    private void publishCabs(SharedSection gate) {
      for (var entry : cabs.entrySet()) {
        entry.getValue().publish(gate, entry.getKey());
      }
    }

    /** 只有账本交接成功后才能解除离区车辆的附加限制。其余车辆沿用本帧。 */
    private void handoverCabs(Optional<SharedSection> next) {
      cabs.entrySet()
          .removeIf(
              entry -> {
                if (next.isPresent() && next.get().member(entry.getKey())) {
                  return false;
                }
                entry.getValue().link().releaseSection();
                return true;
              });
      next.ifPresent(this::publishCabs);
    }

    /** 先登记禁止放行，落盘成功且收到下一份完整帧才可共享。重启恢复要求原名单、同服同图同方向。 */
    private void arm(
        SectionRoster proposal,
        SectionPath path,
        long stamp,
        TrainObservations.Budget budget,
        Map<String, Cab> admitted) {
      if (!canPersist()) {
        throw new IllegalArgumentException("section-storage");
      }
      var gate =
          section.isPresent()
              ? section.get().lockedReplacement(path)
              : new SharedSection(proposal, CLOCK, path);
      for (var resource : gate.resources()) {
        budget.check();
        for (var owner : ledger.claimsOn(resource)) {
          if (!gate.member(owner.trainName())) {
            throw new IllegalArgumentException("section-occupied");
          }
        }
      }
      budget.check();
      if (ledger.version() != stamp) {
        throw new IllegalArgumentException("section-stale");
      }
      boolean first = section.isEmpty();
      install(gate, stamp);
      cabs.clear();
      cabs.putAll(admitted);
      publishCabs(gate);
      if (first) {
        persist();
      }
      armed = true;
      frontClear = false;
    }

    void freeze() {
      armed = false;
      supervised = List.of();
      section.ifPresent(SharedSection::freeze);
      if (plugin.isEnabled() && plugin.getServer().isPrimaryThread()) {
        stopLoaded();
      }
    }

    private void check() {
      if (section.isEmpty()) {
        return;
      }
      var gate = section.get();
      if (gate.active() && (!gate.limitsValid() || storage.isCompletedExceptionally())) {
        armed = false;
        gate.freeze();
        plugin.getLoggerManager().warn("CBTC 区间监督超时或存储失效，保留封锁");
      }
      if (!gate.active()) {
        stopLoaded();
      }
    }

    private void stopLoaded() {
      if (section.isEmpty()) {
        return;
      }
      for (var member : section.get().roster().members()) {
        for (var id : member.cars()) {
          try {
            var cart = CartPropertiesStore.getByUUID(id);
            if (cart == null || cart.getTrainProperties() == null) {
              continue;
            }
            var group = cart.getTrainProperties().getHolder();
            if (group == null || group.isUnloaded() || !group.isValid()) {
              continue;
            }
            var handle = new TrainCartsRuntimeHandle(group);
            var head = TrainObservations.existingCart(group.head()).getUUID();
            var cab = cabs.get(member.name());
            boolean sameName = member.name().equals(handle.properties().getTrainName());
            boolean alreadyStopped = stopped.contains(head);
            boolean held =
                sameName
                    && !section.get().revoked()
                    && !storage.isCompletedExceptionally()
                    && cab != null
                    && cab.holdsStopped(
                        handle, plugin.getDriveSessionManager(), armed, alreadyStopped);
            if (!held
                && (!alreadyStopped
                    || handle.isMoving()
                    || handle.properties().getSpeedLimit() > 0)) {
              runtime.stopSectionTrain(handle);
              stopped.add(head);
            }
            if (group.size() == member.cars().size() && sameName) {
              break;
            }
          } catch (RuntimeException | LinkageError failure) {
            plugin.getLoggerManager().warn("CBTC 停车重试 " + member.name() + " " + failure);
          }
        }
      }
    }

    /** 本拍预算耗尽，只执行收紧动作。首帧前原地保持锁闭，已共享时只允许一次原期限内的制动。 */
    boolean miss(long tick, TrainObservations observations, TickSupervision guard) {
      if (!armed || section.isEmpty() || storage.isCompletedExceptionally()) {
        return false;
      }
      var gate = section.orElseThrow();
      frontClear = false;
      if (!gate.active() && supervised.isEmpty()) {
        if (gate.revoked() || waitingFrom >= 0) {
          return false;
        }
        waitingFrom = tick;
        guard.interrupt();
        return true;
      }
      var base =
          gate.brake(
              tick,
              ledger.version(),
              (i, train) -> {
                var h = supervised.get(i);
                if (!h.isValid()
                    || !observations.matches(h, train)
                    || !h.properties().getTrainName().equals(train.name())
                    || !sameControl(h, train.name())) {
                  throw new IllegalStateException("section-control");
                }
                return h.currentSpeedBlocksPerTick() * 20;
              },
              observations);
      if (base.isEmpty()) {
        return false;
      }
      var batch = base.get();
      guard.retainBaseline(batch);
      observations.retainBaseline(batch);
      for (int i = 0; i < batch.grants().size(); i++) {
        applyLimit(gate, supervised.get(i), batch.grants().get(i).train(), batch.version());
      }
      return gate.limitsValid() && batch.version() == ledger.version();
    }

    /** 常规下发和超时制动共用实际驾驶方式、车载限速和最后一次账本核对。 */
    private void applyLimit(
        SharedSection gate, TrainCartsRuntimeHandle h, ShadowFrame.Train train, long version) {
      var cab = cabs.get(train.name());
      double limit;
      if (cab == null) {
        limit = gate.requiredSpeed(train.name());
      } else {
        var indication = cab.publish(gate, train.name());
        if (indication.locked()) {
          throw new IllegalArgumentException("section-invalidated");
        }
        limit =
            indication.limit().isPresent()
                ? indication.limit().get().capBps()
                : Double.POSITIVE_INFINITY;
      }
      if (version != ledger.version()) {
        throw new IllegalArgumentException("section-invalidated");
      }
      boolean manual = cab != null && cab.manual();
      if (limit <= 0) {
        if (h.isMoving() || (!manual && h.properties().getSpeedLimit() > 0)) {
          runtime.stopSectionTrain(h);
        }
      } else if (!manual && h.properties().getSpeedLimit() > limit / 20) {
        h.properties().setSpeedLimit(limit / 20);
      }
    }

    /** 同一主线程帧内完成所有车辆身份复核，再发布跟驰许可。没有斜坡时也必须直接夹紧实际速度。 */
    boolean advance(
        ShadowFrame source,
        MovingAuthority.Batch batch,
        TrainObservations observations,
        TickSupervision guard,
        double fraction,
        java.util.function.BooleanSupplier current,
        TrainObservations.Budget budget) {
      var gate = section.orElseThrow();
      if (storage.isCompletedExceptionally()) {
        throw new IllegalStateException("section-storage");
      }
      if (!armed || gate.revoked() || (gate.active() && !gate.limitsValid())) {
        throw new IllegalStateException("section-inactive");
      }
      if (!gate.active()) {
        if (waitingFrom >= 0 && batch.sequence() - waitingFrom < TickSupervision.REQUIRED_FRAMES) {
          return true;
        }
        // 确认到首帧之间可能跨越多次异步写盘等待。此时尚无旧许可可供 fresh 检查。
        if (!guard.eligible(batch.sequence())) {
          armed = false;
          throw new IllegalArgumentException("section-continuity");
        }
        if (!storage.isDone()) {
          return true;
        }
        storage.join();
      }
      var handles = new ArrayList<TrainCartsRuntimeHandle>(batch.grants().size());
      for (var grant : batch.grants()) {
        budget.check();
        var h = observations.handle(grant.train());
        if (!h.isValid()
            || !sameControl(h, grant.train().name())
            || !h.worldId().equals(gate.roster().world())
            || !h.properties().getTrainName().equals(grant.train().name())) {
          throw new IllegalArgumentException("section-control");
        }
        handles.add(h);
      }
      if (batch.version() != ledger.version()) {
        throw new IllegalArgumentException("section-stamp");
      }
      gate.renew(source, batch, fraction, current, budget);
      supervised = handles;
      waitingFrom = -1;
      stopped.clear();
      for (int i = 0; i < handles.size(); i++) {
        budget.check();
        var h = handles.get(i);
        var train = batch.grants().get(i).train();
        applyLimit(gate, h, train, batch.version());
      }
      budget.check();
      if (!gate.fresh() || batch.version() != ledger.version()) {
        throw new IllegalArgumentException("section-invalidated");
      }
      boolean wasClear = frontClear;
      frontClear =
          batch.grants().getFirst().train().tail()
              > gate.roster().ends().get(gate.roster().exit() - 1);
      if (!wasClear || !frontClear || !canPersist() || !canHandover(gate.roster(), batch, ledger)) {
        return true;
      }
      var front = batch.grants().getFirst().train();
      // 正式下游占用已经取得。只释放已双帧出清的本车内部足迹，不碰他车和下游窗口。
      var cleared = gate.resources();
      var token =
          source.fixedReplay().orElseThrow().evidence().get(front.headId()).token().orElseThrow();
      if (token.resources().stream().anyMatch(cleared::contains)) {
        return true;
      }
      // 令牌仍压住出口时每帧都可能来到这里，等真正可交接后再构造下一批的索引。
      Optional<SharedSection> next = Optional.empty();
      if (handles.size() > 2) {
        next = Optional.of(gate.following());
      }
      budget.check();
      if (!gate.fresh()
          || !ledger.handoverSection(batch.version(), gate, next, front.name(), cleared)) {
        throw new IllegalStateException("section-exit");
      }
      attach(next);
      handoverCabs(next);
      armed = next.isPresent();
      frontClear = false;
      persist();
      if (next.isPresent()) {
        guard.handover(front);
      }
      observations.handover(front, gate.roster().ends().get(gate.roster().exit() - 1));
      plugin.getLoggerManager().info("CBTC 已交还固定闭塞 " + front.name());
      return next.isPresent();
    }
  }

  /** 出口整边必须是独占的真实行车许可。只剩一列时还须确认其车体由正式资源覆盖。 */
  static boolean canHandover(
      SectionRoster roster, MovingAuthority.Batch batch, SimpleOccupancyManager ledger) {
    var front = batch.grants().getFirst();
    if (front.tail() <= roster.ends().get(roster.exit() - 1)
        || front.train().fixed() == SignalAspect.STOP) {
      return false;
    }
    int last = batch.grants().size() == 2 ? 2 : 1;
    for (int k = 0; k < last; k++) {
      var grant = batch.grants().get(k);
      int head = SectionPlan.edgeAt(roster.ends(), grant.train().head());
      if (head >= roster.ends().size()) {
        return false;
      }
      // 车头正压接缝时，和逐帧监督一样要求两侧都有正式保护。
      int lastEdge = SectionPlan.lastCoveredEdge(roster.ends(), grant.train().head());
      for (int i = SectionPlan.edgeAt(roster.ends(), grant.tail()); i <= lastEdge; i++) {
        var edge =
            OccupancyResource.forEdge(
                EdgeId.undirected(
                    NodeId.of(roster.nodes().get(i)), NodeId.of(roster.nodes().get(i + 1))));
        var claims = ledger.claimsOn(edge);
        boolean internal = i > 0 && i < roster.exit();
        if (k > 0
            && claims.stream()
                .anyMatch(
                    c ->
                        !c.trainName().equals(grant.train().name())
                            && !(internal && c.trainName().equals(front.train().name())))) {
          return false;
        }
        if (claims.stream()
            .noneMatch(
                c ->
                    c.trainName().equals(grant.train().name())
                        && (c.role() == ClaimRole.MOVEMENT_REQUIRED
                            || c.role() == ClaimRole.PHYSICAL_FOOTPRINT
                            || c.role() == ClaimRole.PROTECTIVE_RETAIN
                            || c.role() == ClaimRole.HOLD_ONLY))) {
          return false;
        }
        if (k == 0
            && (claims.size() != 1
                || (i == head
                    && ledger.movementOwnership(edge, grant.train().name())
                        != MovementOwnership.REQUIRED))) {
          return false;
        }
      }
    }
    return true;
  }
}
