package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.OptionalLong;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.SpeedCurveType;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainConfig;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainType;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.ControlAuthority;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SpeedEnvelope;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ClaimRole;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.junit.jupiter.api.Test;

/** 执行层与逐 tick 限速斜坡的衔接。 */
class TrainLaunchManagerSpeedRampTest {

  private static final double TICKS = 20.0;
  private static final TrainConfig EMU = new TrainConfig(TrainType.EMU, 0.8, 1.0);

  /** 进站窗口内的进站限速：保持约束，固定为 {@code bps}。 */
  private static SpeedEnvelope approachHold(double bps) {
    return SpeedEnvelope.empty().withHold(traveled -> bps);
  }

  /** 已有驾驶动作锁牵引时，运动中仍要硬停，放行后仍沿用停前线路限速。 */
  @Test
  void manualHoldDoesNotBecomePermanentLineSpeed() {
    var limit = RampTestSupport.speedLimitStore(.5);
    var authority =
        new ControlAuthority() {
          @Override
          public boolean isDriverControlled(TrainProperties properties) {
            return true;
          }

          @Override
          public boolean holdsForSection(TrainProperties properties) {
            return true;
          }
        };
    var manager = new TrainLaunchManager(new SpeedLimitRamp(tick -> () -> {}), authority);
    manager.setSectionLimit(name -> 0);
    var train = new RampTestSupport.MovingTrain(limit.properties(), 0);
    train.moving = false;
    var blocked = contextFreeProceed(manager, train, limit, 22);
    assertEquals(0, blocked.finalTargetBps());
    assertEquals(.5, limit.properties().getSpeedLimit());
    train.moving = true;
    train.speedBpt = .2;
    contextFreeProceed(manager, train, limit, 22);
    assertEquals(0, train.speedBpt);
    manager.setSectionLimit(null);
    contextFreeProceed(manager, train, limit, 22);
    assertEquals(.5, limit.properties().getSpeedLimit());

    // 硬停未能确认停稳时仍须写零，不能只依靠下一拍的驾驶积分。
    var moving =
        new RampTestSupport.MovingTrain(limit.properties(), .2) {
          @Override
          public void stopForSection() {}
        };
    manager.setSectionLimit(name -> 0);
    contextFreeProceed(manager, moving, limit, 22);
    assertEquals(0, limit.properties().getSpeedLimit());
  }

  /** 同一 tick 较晚的信号、推进点和补牵引不得覆盖共享上界。失联要清除旧斜坡并硬停。 */
  @Test
  void sharedAuthorityCapsSignalAndProgressAndStopsOnLoss() {
    var ramp = new SpeedLimitRamp(tick -> () -> {});
    var manager = new TrainLaunchManager(ramp);
    var limit = RampTestSupport.speedLimitStore(.5);
    var train = new RampTestSupport.MovingTrain(limit.properties(), .5);
    manager.setSectionLimit(name -> 6);
    signalTick(manager, train, limit, 22, approachHold(12));
    assertTrue(limit.properties().getSpeedLimit() <= 6 / TICKS);
    assertTrue(contextFreeProceed(manager, train, limit, 22).finalTargetBps() <= 6);
    manager.setSectionLimit(name -> 0);
    var stopped = contextFreeProceed(manager, train, limit, 22);
    assertEquals("section_stop", stopped.finalLimiterSource());
    assertEquals(0, limit.properties().getSpeedLimit());
    assertEquals(0, ramp.size());
    manager.setSectionLimit(null);
    assertEquals(0, limit.properties().getSpeedLimit());
  }

  @Test
  void contextFreeProceedDoesNotLiftAboveTheApproachHold() {
    // 实服 2026-09-27 SURC-MT-LP-5410：进站限速 10 bps 时过节点，推进放行把限速抬回 22.22 bps，下一拍信号 tick 再砍回 10。
    SpeedLimitRamp ramp = new SpeedLimitRamp(tick -> () -> {});
    TrainLaunchManager manager = new TrainLaunchManager(ramp);
    RampTestSupport.SpeedLimitStore limit = RampTestSupport.speedLimitStore(10.0 / TICKS);
    RampTestSupport.MovingTrain train =
        new RampTestSupport.MovingTrain(limit.properties(), 10.0 / TICKS);

    signalTick(manager, train, limit, 22.22, approachHold(10.0));
    TrainLaunchManager.ControlApplicationResult result =
        contextFreeProceed(manager, train, limit, 22.22);

    assertEquals(10.0 / TICKS, limit.properties().getSpeedLimit(), 1.0e-9);
    assertEquals(10.0, result.finalTargetBps(), 1.0e-9);
    assertEquals("speed_ceiling_hold", result.finalLimiterSource());
    assertTrue(
        train.accelerateCalls == 0 || train.lastAccelerateTargetBpt <= 10.0 / TICKS + 1.0e-9,
        "推进放行不得把列车牵引到高于进站限速的速度");
  }

  @Test
  void contextFreeProceedHoldsTheRampedApproachValue() {
    SpeedLimitRamp ramp = new SpeedLimitRamp(tick -> () -> {});
    TrainLaunchManager manager = new TrainLaunchManager(ramp);
    SpeedEnvelope envelope = SpeedEnvelope.empty().withHold(SpeedEnvelope.braking(40.0, 10.0, 1.0));
    double commanded = envelope.limitBps(0.0);
    RampTestSupport.SpeedLimitStore limit = RampTestSupport.speedLimitStore(commanded / TICKS);
    RampTestSupport.MovingTrain train =
        new RampTestSupport.MovingTrain(limit.properties(), commanded / TICKS);

    signalTick(manager, train, limit, 22.22, envelope);
    for (int tick = 0; tick < 20; tick++) {
      ramp.tick();
      train.speedBpt = limit.properties().getSpeedLimit();
    }
    double rampedBpt = limit.properties().getSpeedLimit();
    assertTrue(rampedBpt < commanded / TICKS - 0.02, "一秒后斜坡应已下调约 1 bps");

    contextFreeProceed(manager, train, limit, 22.22);

    double heldBpt = limit.properties().getSpeedLimit();
    assertTrue(heldBpt <= rampedBpt + 1.0e-12, "推进放行不得越过斜坡已下调到的值");
    assertTrue(heldBpt >= rampedBpt - SpeedLimitRamp.WRITE_STEP_BPT, "只应按进站曲线的当前值封顶");
    // 推进放行自己写了限速，斜坡须认下而不是当成外部改写退出。
    assertTrue(ramp.holdLimitBps(train).isPresent());
  }

  @Test
  void contextFreeProceedStillRelaunchesAfterASlowdownClears() {
    // 减速解除后信号 tick 只按加速度限幅逐拍上调限速、运动中不发 launch；过节点的推进放行是补牵引的来源，不能被周期命令值扣住。
    SpeedLimitRamp ramp = new SpeedLimitRamp(tick -> () -> {});
    TrainLaunchManager manager = new TrainLaunchManager(ramp);
    RampTestSupport.SpeedLimitStore limit = RampTestSupport.speedLimitStore(10.0 / TICKS);
    RampTestSupport.MovingTrain train =
        new RampTestSupport.MovingTrain(limit.properties(), 10.0 / TICKS);
    // 前方远处还有一条限速边：登记了斜坡，但它此处不收紧，也不是保持约束。
    SpeedEnvelope farSlowEdge = SpeedEnvelope.empty().with(SpeedEnvelope.braking(500.0, 10.0, 1.0));

    signalTick(manager, train, limit, 10.0, farSlowEdge);
    signalTick(manager, train, limit, 22.22, farSlowEdge);
    assertEquals(1, ramp.size());
    assertTrue(limit.properties().getSpeedLimit() < 22.22 / TICKS, "信号 tick 的上调应被加速度限幅压住");

    TrainLaunchManager.ControlApplicationResult result =
        contextFreeProceed(manager, train, limit, 22.22);

    assertEquals(22.22 / TICKS, limit.properties().getSpeedLimit(), 1.0e-9);
    assertEquals(22.22 / TICKS, train.lastAccelerateTargetBpt, 1.0e-9, "推进放行应照旧补牵引到线路速度");
    assertEquals("none", result.finalLimiterSource());
  }

  @Test
  void contextFreeProceedKeepsOldBehaviourWithoutDispatchCommand() {
    SpeedLimitRamp ramp = new SpeedLimitRamp(tick -> () -> {});
    TrainLaunchManager manager = new TrainLaunchManager(ramp);
    RampTestSupport.SpeedLimitStore limit = RampTestSupport.speedLimitStore(10.0 / TICKS);
    RampTestSupport.MovingTrain train =
        new RampTestSupport.MovingTrain(limit.properties(), 10.0 / TICKS);

    contextFreeProceed(manager, train, limit, 22.22);

    assertEquals(22.22 / TICKS, limit.properties().getSpeedLimit(), 1.0e-9);
  }

  /** 试验退出不主动提速。旧速度向量仍高时下一轮信号从实际限速继续限幅，新的正式限速仍立即生效。 */
  @Test
  void afterTrialNormalControlUsesLastAppliedCapAndHonorsNewRestrictions() {
    var ramp = new SpeedLimitRamp(tick -> () -> {});
    var manager = new TrainLaunchManager(ramp);
    var limit = RampTestSupport.speedLimitStore(0.8);
    var train = new RampTestSupport.MovingTrain(limit.properties(), 0.8);
    train.foreignAction = false;
    signalTick(manager, train, limit, 16, approachHold(16));
    assertEquals(
        SpeedLimitRamp.Tightening.LOWERED,
        manager.tightenAutomaticLimit(train, limit.properties(), 10, () -> true));
    ramp.tick();
    assertEquals(0.5, limit.properties().getSpeedLimit(), 1e-9);
    assertEquals(0, train.accelerateCalls);
    signalTick(manager, train, limit, 16, approachHold(16));
    assertTrue(limit.properties().getSpeedLimit() < 0.8);
    signalTick(manager, train, limit, 6, approachHold(6));
    assertEquals(0.3, limit.properties().getSpeedLimit(), 1e-9);
    train.speedBpt = 0.3;
    signalTick(manager, train, limit, 12, approachHold(12));
    assertEquals(0.6, limit.properties().getSpeedLimit(), 1e-9);
  }

  /** 旧速度向量维持在 10 bps，实际位移由斜坡截住。换边重算得到更长距离也不能把车弹回原速。 */
  @Test
  void heldStopTracksDistanceBetweenSignalTicksAndNeverReacceleratesAcrossEdges() {
    var ramp = new SpeedLimitRamp(tick -> () -> {});
    var manager = new TrainLaunchManager(ramp);
    var limit = RampTestSupport.speedLimitStore(0.5);
    var train = new RampTestSupport.MovingTrain(limit.properties(), 0.5);
    train.foreignAction = false;
    heldStop(manager, train, OptionalLong.of(50));
    int calls = train.accelerateCalls;
    for (int tick = 0; tick < 20; tick++) {
      double previous = limit.properties().getSpeedLimit();
      ramp.tick();
      double current = limit.properties().getSpeedLimit();
      assertTrue(current <= previous && previous - current < 0.01);
    }
    double beforeEdge = limit.properties().getSpeedLimit();
    assertEquals(9.0, beforeEdge * TICKS, 0.15);
    assertEquals(calls, train.accelerateCalls);
    assertEquals(
        SpeedLimitRamp.Tightening.UNAVAILABLE,
        manager.tightenAutomaticLimit(train, limit.properties(), 6, () -> true));
    heldStop(manager, train, OptionalLong.of(52));
    assertTrue(limit.properties().getSpeedLimit() <= beforeEdge);
    contextFreeProceed(manager, train, limit, 22);
    assertTrue(limit.properties().getSpeedLimit() <= beforeEdge);
    signalTick(manager, train, limit, 6, approachHold(6));
    assertEquals(0.3, limit.properties().getSpeedLimit(), 1e-9);
    assertEquals(
        SpeedLimitRamp.Tightening.LOWERED,
        manager.tightenAutomaticLimit(train, limit.properties(), 5, () -> true));
  }

  /** 试验下调后的向量可能仍很高。正常制动要继承实际限速，随后立即关闭试验写入口。 */
  @Test
  void trialCannotRaiseOrRetakeAStoppingRamp() {
    var ramp = new SpeedLimitRamp(tick -> () -> {});
    var manager = new TrainLaunchManager(ramp);
    var limit = RampTestSupport.speedLimitStore(0.8);
    var train = new RampTestSupport.MovingTrain(limit.properties(), 0.8);
    train.foreignAction = false;
    signalTick(manager, train, limit, 16, approachHold(16));
    assertEquals(
        SpeedLimitRamp.Tightening.LOWERED,
        manager.tightenAutomaticLimit(train, limit.properties(), 10, () -> true));
    heldStop(manager, train, OptionalLong.of(150));
    assertEquals(0.5, limit.properties().getSpeedLimit(), 1e-9);
    assertEquals(
        SpeedLimitRamp.Tightening.UNAVAILABLE,
        manager.tightenAutomaticLimit(train, limit.properties(), 8, () -> true));
    limit.properties().setSpeedLimit(0.1);
    ramp.tick();
    assertEquals(0, ramp.size());
    assertEquals(0.1, limit.properties().getSpeedLimit());
  }

  /** 缺少新的授权证据时当拍停车，不允许上一次的斜坡继续执行。 */
  @Test
  void missingDistanceCancelsHeldStopImmediately() {
    var ramp = new SpeedLimitRamp(tick -> () -> {});
    var manager = new TrainLaunchManager(ramp);
    var limit = RampTestSupport.speedLimitStore(0.5);
    var train = new RampTestSupport.MovingTrain(limit.properties(), 0.5);
    heldStop(manager, train, OptionalLong.of(50));
    assertEquals(1, ramp.size());
    heldStop(manager, train, OptionalLong.empty());
    ramp.tick();
    assertEquals(0, ramp.size());
    assertEquals(0.0, limit.properties().getSpeedLimit());
    assertEquals(0.0, train.speedBpt);
  }

  /** 剩余不足一次通常写入步长时，降至零仍须生效。 */
  @Test
  void heldStopAtBoundaryClearsResidualVelocity() {
    var ramp = new SpeedLimitRamp(tick -> () -> {});
    var limit = RampTestSupport.speedLimitStore(0.003);
    var train = new RampTestSupport.MovingTrain(limit.properties(), 0.003);
    ramp.armStop(train, limit.properties(), 0.06, SpeedEnvelope.braking(0.002, 0, 1), 20);
    ramp.tick();
    assertEquals(0, ramp.size());
    assertEquals(0.0, limit.properties().getSpeedLimit());
    assertEquals(0.0, train.speedBpt);
    assertEquals(0, train.accelerateCalls);
  }

  /** 绿灯下的授权上限在慢边上未生效，进入快边后仍要等完整重算才能越过。 */
  @Test
  void authorityAboveSlowEdgeStillCapsProgressUntilFullRefresh() {
    var ramp = new SpeedLimitRamp(tick -> () -> {});
    var manager = new TrainLaunchManager(ramp);
    var limit = RampTestSupport.speedLimitStore(8.0 / TICKS);
    var train = new RampTestSupport.MovingTrain(limit.properties(), 8.0 / TICKS);
    var held = SpeedEnvelope.empty().withSignalCap(12);
    assertEquals(8, signalTick(manager, train, limit, 8, held).finalTargetBps(), 1e-9);
    assertEquals(12, contextFreeProceed(manager, train, limit, 22).finalTargetBps(), 1e-9);
    ramp.tick();
    assertEquals(12, limit.properties().getSpeedLimit() * TICKS, 1e-9);
    assertEquals(12, contextFreeProceed(manager, train, limit, 24).finalTargetBps(), 1e-9);
    var clear = SpeedEnvelope.empty().withSignalCap(Double.POSITIVE_INFINITY);
    assertTrue(signalTick(manager, train, limit, 22, clear).finalTargetBps() > 12);
    assertEquals(0, ramp.size());
  }

  /** 同一前车的距离跨边换算前后相同，过节点的发车命令也不得跳出跟车曲线。 */
  @Test
  void followingCurveKeepsTheSameCeilingAcrossAdjacentEdgesAndYieldsToYellow() {
    var ramp = new SpeedLimitRamp(tick -> () -> {});
    var manager = new TrainLaunchManager(ramp);
    var limit = RampTestSupport.speedLimitStore(1);
    var train = new RampTestSupport.MovingTrain(limit.properties(), 1);
    var before = SpeedEnvelope.empty().withHold(SpeedEnvelope.following(160, 40, 10, 1));
    var after = SpeedEnvelope.empty().withHold(SpeedEnvelope.following(120, 40, 10, 1));
    assertEquals(before.limitBps(40), after.limitBps(0), 1e-9);
    assertEquals(10.0, after.limitBps(200));
    signalTick(manager, train, limit, 20, before);
    for (int tick = 0; tick < 20; tick++) {
      ramp.tick();
    }
    double lowered = limit.properties().getSpeedLimit();
    assertTrue(lowered * TICKS < before.limitBps(0));
    contextFreeProceed(manager, train, limit, 22);
    assertTrue(limit.properties().getSpeedLimit() <= lowered);
    manager.applyControl(
        train,
        limit.properties(),
        SignalAspect.CAUTION,
        8,
        EMU,
        false,
        OptionalLong.empty(),
        Optional.empty(),
        runtimeSettings(),
        StopControlMode.BRAKING_TO_PLANNED_STOP,
        approachHold(8));
    assertEquals(0.4, limit.properties().getSpeedLimit(), 1e-9);
  }

  /** A→B 还剩 20 格时，B→C 的占用只允许按到 B 的距离做预减速。 */
  @Test
  void followingMeasuresNearBoundaryAndRejectsMismatchedEvidence() {
    var a = NodeId.of("A");
    var b = NodeId.of("B");
    var c = NodeId.of("C");
    var edge = OccupancyResource.forEdge(EdgeId.undirected(b, c));
    var claim =
        new OccupancyClaim(
            edge,
            "leader",
            Optional.empty(),
            Instant.EPOCH,
            Duration.ZERO,
            Optional.empty(),
            ClaimRole.PROTECTIVE_RETAIN);
    var scanned = new RuntimeDispatchService.ForwardOccupancy(a, 200, 100, claim);
    assertEquals(200, scanned.signalDistance());
    assertEquals(OptionalLong.of(20), scanned.distanceFromHead(a, 80, OptionalLong.empty()));
    assertTrue(scanned.distanceFromHead(b, 0, OptionalLong.empty()).isEmpty());
    assertTrue(scanned.distanceFromHead(a, 80, OptionalLong.of(20)).isEmpty());
    var queued =
        new OccupancyClaim(
            edge,
            "waiting",
            Optional.empty(),
            Instant.EPOCH,
            Duration.ZERO,
            Optional.empty(),
            ClaimRole.QUEUE_POSITION);
    assertTrue(
        new RuntimeDispatchService.ForwardOccupancy(a, 200, 100, queued)
            .distanceFromHead(a, 80, OptionalLong.empty())
            .isEmpty());
  }

  /** 推进点重新获准后，原停车点不应再把列车刹停；仍须保留原速上限等下一次完整计算。 */
  @Test
  void acceptedProgressFreezesTheCapInsteadOfDrivingToTheOldStop() {
    var ramp = new SpeedLimitRamp(tick -> () -> {});
    var manager = new TrainLaunchManager(ramp);
    var limit = RampTestSupport.speedLimitStore(0.5);
    var train = new RampTestSupport.MovingTrain(limit.properties(), 0.5);
    heldStop(manager, train, OptionalLong.of(1));
    double cap = limit.properties().getSpeedLimit();
    contextFreeProceed(manager, train, limit, 18);
    for (int i = 0; i < 40; i++) {
      ramp.tick();
    }
    contextFreeProceed(manager, train, limit, 18);
    assertEquals(cap, limit.properties().getSpeedLimit(), 1e-9);
    assertTrue(train.isMoving());
    signalTick(manager, train, limit, 1, approachHold(1));
    assertEquals(0.05, limit.properties().getSpeedLimit(), 1e-9);
  }

  /** 限速已经截住车辆但 TC 向量未缩短，放行先清除残余速度；向量同步后照常提速。 */
  @Test
  void clearedLeaderDoesNotRestoreStaleVelocity() {
    var ramp = new SpeedLimitRamp(tick -> () -> {});
    var manager = new TrainLaunchManager(ramp);
    var limit = RampTestSupport.speedLimitStore(0.5);
    var train = new RampTestSupport.MovingTrain(limit.properties(), 0.5);
    train.foreignAction = false;
    heldStop(manager, train, OptionalLong.of(50));
    for (int i = 0; i < 20; i++) {
      ramp.tick();
    }
    double cap = limit.properties().getSpeedLimit();
    signalTick(manager, train, limit, 20, SpeedEnvelope.empty());
    assertEquals(cap, limit.properties().getSpeedLimit(), 1e-9);
    assertEquals(cap, train.lastAccelerateTargetBpt, 1e-9);
    train.speedBpt = cap;
    signalTick(manager, train, limit, 20, SpeedEnvelope.empty());
    assertEquals(1, limit.properties().getSpeedLimit(), 1e-9);
  }

  /** 同步属性回调写入外部上限后，旧斜坡不可再认领或补牵引。 */
  @Test
  void rampYieldsImmediatelyToSynchronousForeignLimit() {
    var ramp = new SpeedLimitRamp(tick -> () -> {});
    var limit = RampTestSupport.speedLimitStore(0.8);
    var train = new RampTestSupport.MovingTrain(limit.properties(), 0.2);
    train.foreignAction = false;
    ramp.arm(train, limit.properties(), 16, approachHold(10), 20, 0.01);
    org.mockito.Mockito.doAnswer(
            call -> {
              limit.properties().setSpeedLimit(0.4);
              return null;
            })
        .when(limit.properties())
        .setSpeedLimit(0.5);
    ramp.tick();
    assertEquals(0.4, limit.properties().getSpeedLimit());
    assertEquals(0, train.accelerateCalls);
    assertEquals(0, ramp.size());
  }

  private static void heldStop(
      TrainLaunchManager manager, RampTestSupport.MovingTrain train, OptionalLong distance) {
    manager.applyControl(
        train,
        train.properties(),
        SignalAspect.STOP,
        0,
        EMU,
        false,
        distance,
        Optional.empty(),
        runtimeSettings(),
        StopControlMode.BRAKING_WITHIN_AUTHORITY,
        null);
  }

  @Test
  void stopReleasesTheRamp() {
    SpeedLimitRamp ramp = new SpeedLimitRamp(tick -> () -> {});
    TrainLaunchManager manager = new TrainLaunchManager(ramp);
    RampTestSupport.SpeedLimitStore limit = RampTestSupport.speedLimitStore(10.0 / TICKS);
    RampTestSupport.MovingTrain train =
        new RampTestSupport.MovingTrain(limit.properties(), 10.0 / TICKS);
    signalTick(manager, train, limit, 22.22, approachHold(10.0));
    assertEquals(1, ramp.size());

    manager.applyControl(
        train,
        limit.properties(),
        SignalAspect.STOP,
        0.0,
        EMU,
        false,
        OptionalLong.of(60L),
        Optional.empty(),
        runtimeSettings(),
        StopControlMode.BRAKING_TO_PLANNED_STOP,
        SpeedEnvelope.empty());

    assertEquals(0, ramp.size());
  }

  @Test
  void onlyMovingTrainsWithConstraintsAreRegistered() {
    SpeedLimitRamp ramp = new SpeedLimitRamp(tick -> () -> {});
    TrainLaunchManager manager = new TrainLaunchManager(ramp);
    RampTestSupport.SpeedLimitStore limit = RampTestSupport.speedLimitStore(0.0);
    RampTestSupport.MovingTrain stationary =
        new RampTestSupport.MovingTrain(limit.properties(), 0.0);
    stationary.moving = false;
    signalTick(manager, stationary, limit, 22.22, approachHold(10.0));
    assertEquals(0, ramp.size(), "静止列车不登记");

    RampTestSupport.SpeedLimitStore cruisingLimit = RampTestSupport.speedLimitStore(0.5);
    RampTestSupport.MovingTrain cruising =
        new RampTestSupport.MovingTrain(cruisingLimit.properties(), 0.5);
    signalTick(manager, cruising, cruisingLimit, 10.0, SpeedEnvelope.empty());
    assertEquals(0, ramp.size(), "没有随距离收紧的约束时不登记");
  }

  @Test
  void consistMaxSpeedCapsTheCommand() {
    // 车型最高速度 15 bps：线路 22.22 bps（含晚点追赶放宽后的限速）也只给到 15。
    SpeedLimitRamp ramp = new SpeedLimitRamp(tick -> () -> {});
    TrainLaunchManager manager = new TrainLaunchManager(ramp);
    RampTestSupport.SpeedLimitStore limit = RampTestSupport.speedLimitStore(10.0 / TICKS);
    RampTestSupport.MovingTrain train =
        new RampTestSupport.MovingTrain(limit.properties(), 10.0 / TICKS);
    TrainConfig capped =
        new TrainConfig(TrainType.EMU, 0.8, 1.0, java.util.OptionalDouble.of(15.0));

    manager.applyControl(
        train,
        limit.properties(),
        SignalAspect.PROCEED,
        22.22,
        capped,
        true,
        OptionalLong.empty(),
        Optional.empty(),
        runtimeSettings());

    assertEquals(15.0 / TICKS, limit.properties().getSpeedLimit(), 1.0e-9);
    assertTrue(train.lastAccelerateTargetBpt <= 15.0 / TICKS + 1.0e-9, "牵引目标同样不超过车型最高速度");
  }

  private static TrainLaunchManager.ControlApplicationResult signalTick(
      TrainLaunchManager manager,
      RampTestSupport.MovingTrain train,
      RampTestSupport.SpeedLimitStore limit,
      double targetBps,
      SpeedEnvelope envelope) {
    return manager.applyControl(
        train,
        limit.properties(),
        SignalAspect.PROCEED,
        Math.min(targetBps, envelope.limitBps(0.0)),
        EMU,
        false,
        OptionalLong.empty(),
        Optional.empty(),
        runtimeSettings(),
        StopControlMode.BRAKING_TO_PLANNED_STOP,
        envelope);
  }

  private static TrainLaunchManager.ControlApplicationResult contextFreeProceed(
      TrainLaunchManager manager,
      RampTestSupport.MovingTrain train,
      RampTestSupport.SpeedLimitStore limit,
      double targetBps) {
    return manager.applyControl(
        train,
        limit.properties(),
        SignalAspect.PROCEED,
        targetBps,
        EMU,
        true,
        OptionalLong.empty(),
        Optional.empty(),
        runtimeSettings());
  }

  private static ConfigManager.RuntimeSettings runtimeSettings() {
    return new ConfigManager.RuntimeSettings(
        20,
        10,
        2,
        1,
        1,
        3,
        4.0,
        6.0,
        3.5,
        true,
        SpeedCurveType.PHYSICS,
        1.0,
        0.0,
        0.2,
        60,
        true,
        true,
        2.0,
        8.0,
        0.0,
        1.0,
        1.0,
        3,
        true,
        10,
        Optional.empty(),
        false,
        10,
        Optional.empty(),
        false,
        10,
        Optional.empty());
  }
}
