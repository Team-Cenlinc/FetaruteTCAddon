package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.SpeedLimitRamp.Tightening;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ClaimRole;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.TrainNameNormalizer;

/**
 * 单次踏勘内的附加移动授权。按车体分配连续闭区间，授权只收紧原令牌，不能代替固定进路或启动车辆。 同一条边可被多个范围覆盖，边本身不是持有者的键。上一轮发布的保护不会因新上限缩短就提前消失。
 * 会话持有服务器、世界、图和方向，批次仅在其所属会话内以对象身份消费。
 */
final class MovingAuthority {
  /** 从选区起点量距。end 已扣延迟及制动余量，through 还保护上一轮行车界限。 */
  record Grant(
      ShadowFrame.Train train,
      double tail,
      double end,
      double through,
      EdgeId edge,
      double offset,
      OptionalDouble capBps) {}

  /** 每轮先构造完整不可变结果，再在同一占用版本下发布。 */
  record Batch(
      long sequence,
      long sampledAt,
      long version,
      List<Grant> grants,
      int shared,
      int cleared,
      Map<OccupancyResource, Set<String>> sharedOwners) {
    Batch {
      grants = List.copyOf(grants);
      sharedOwners = Map.copyOf(sharedOwners);
    }
  }

  @FunctionalInterface
  interface Control {
    Tightening tighten(Grant grant, double capBps);
  }

  private final SectionPlan plan;
  private final List<Double> ends;
  private final List<OccupancyResource> edges;
  private final double brakeFraction;
  private Optional<Batch> current = Optional.empty();
  private long consumed = -1;
  private long writes;
  private long shared;
  private long cleared;
  private long frames;

  MovingAuthority(SectionPlan plan, List<Double> ends, double brakeFraction) {
    if (!plan.canObserve()
        || ends.isEmpty()
        || ends.size() != plan.edges().size()
        || !(brakeFraction > 0 && brakeFraction <= 1)) {
      throw new IllegalArgumentException("section");
    }
    this.plan = plan;
    this.edges = plan.edges().stream().map(OccupancyResource::forEdge).toList();
    this.ends = List.copyOf(ends);
    this.brakeFraction = brakeFraction;
  }

  /** 接管名单沿用本次监督按进路排序并校验过的实测里程。 */
  List<Double> measuredEnds() {
    return ends;
  }

  /** 与逐 tick 监督共用按车头降序的结果，不再排序、投影或重算路径。丢帧只取消本批执行资格，不写固定资源。 */
  Batch prepare(
      SimpleOccupancyManager manager,
      ShadowFrame.Result result,
      double margin,
      long stamp,
      int handedOver,
      TrainObservations.Budget budget) {
    var predictions = result.predictions();
    if (!Double.isFinite(margin) || margin < 0 || predictions.isEmpty()) {
      throw new IllegalArgumentException("margin");
    }
    var prior =
        current.filter(
            b ->
                b.sequence() + 1 == result.sequence()
                    && result.sampledAt() > b.sampledAt()
                    && result.sampledAt() - b.sampledAt() < BrakeTrial.MAX_GAP_NANOS
                    && b.grants().size() == predictions.size() + handedOver);
    var grants = new ArrayList<Grant>(predictions.size());
    var names = new HashSet<String>();
    Map<OccupancyResource, Map<String, Boolean>> shared = Map.of();
    double ahead = Double.POSITIVE_INFINITY;
    int sharedPairs = 0;
    int releases = 0;
    int frontEdge = ends.size();
    for (int i = 0; i < predictions.size(); i++) {
      budget.check();
      var prediction = predictions.get(i);
      var train = prediction.train();
      var name = TrainNameNormalizer.normalizeKey(train.name());
      if (name.isEmpty()
          || !names.add(name)
          || !train.routeCode().equals(plan.routes().get(train.route()))
          || train.tail() < 0
          || train.head() > ends.getLast()
          || !Double.isFinite(prediction.limit())
          || prediction.limit() < train.head()
          || prediction.limit() > ends.getLast()
          || prediction.fixedEnd().isEmpty()
          || prediction.limit() > prediction.fixedEnd().getAsDouble()) {
        throw new IllegalArgumentException("range " + train.name());
      }
      double tail = train.tail();
      double room =
          Math.max(
              0,
              Math.min(prediction.remaining(), Math.min(ahead, prediction.limit()) - train.head())
                  - margin);
      if (prediction.aspect() == SignalAspect.STOP || train.fixed() == SignalAspect.STOP) {
        room = 0;
      }
      double end = Math.min(prediction.limit(), train.head() + room);
      double through = end;
      if (prior.isPresent()) {
        var old = prior.get().grants().get(i + handedOver);
        // TickSupervision 在发布前统一核验同序身份、编组和位移。
        // 两次完整观测均严格越线才出清。尾端抖动时退回更保守的位置。
        tail = Math.min(tail, old.train().tail());
        through = Math.max(through, old.through());
        releases += Math.max(0, edgeAt(tail) - edgeAt(old.tail()));
      }
      if (through >= ahead) {
        throw new IllegalArgumentException("range-overlap " + train.name());
      }
      int edge = edgeAt(end);
      if (edge == frontEdge
          && end > (edge == 0 ? 0 : ends.get(edge - 1))
          && ahead < ends.get(edge)) {
        sharedPairs++;
      }
      // 固定核验覆盖至未扣停车余量的界限，压在节点时还会检查下一边。此处必须和
      // verifyRange 采用相同边界。前车尾刚越线时仍保留上一帧压住的边。
      int last = SectionPlan.lastCoveredEdge(ends, prediction.limit());
      for (int joint = frontEdge; joint <= last; joint++) {
        budget.check();
        if (shared.isEmpty()) {
          shared = new HashMap<>();
        }
        var owners = shared.computeIfAbsent(edges.get(joint), unused -> new HashMap<>());
        var leader = grants.getLast().train();
        owners.put(leader.name(), requiresMovement(leader, predictions.get(i - 1).limit(), joint));
        owners.put(train.name(), requiresMovement(train, prediction.limit(), joint));
      }
      frontEdge = edgeAt(tail);
      double offset = end - (edge == 0 ? 0 : ends.get(edge - 1));
      OptionalDouble cap = OptionalDouble.empty();
      // 人工截断的选区出口不是停车点。没有实际前车或内部授权边界时不影响巡航和进站。
      if (room > 0
          && train.speed() > 0
          && (i > 0 || prediction.fixedEnd().orElseThrow() < ends.getLast())) {
        double decel = train.decel() * brakeFraction;
        double value = Math.min(prediction.speedCap().orElse(0), Math.sqrt(2 * decel * room));
        if (Double.isFinite(value) && value > 0) {
          cap = OptionalDouble.of(value);
        }
      }
      grants.add(new Grant(train, tail, end, through, plan.edges().get(edge), offset, cap));
      ahead = tail;
    }
    return new Batch(
        result.sequence(),
        result.sampledAt(),
        stamp,
        grants,
        sharedPairs,
        releases,
        verifyShared(manager, shared, budget));
  }

  private boolean requiresMovement(ShadowFrame.Train train, double end, int edge) {
    return end > train.head() && ends.get(edge) > train.head();
  }

  /** 只有全部实占者都在本帧且分属不相交的范围才允许共同监督。逐边只读一次， 不能用同向、排队或静止车的尾部保护为另一列车补发缺失的前进许可。 */
  private static Map<OccupancyResource, Set<String>> verifyShared(
      SimpleOccupancyManager manager,
      Map<OccupancyResource, Map<String, Boolean>> groups,
      TrainObservations.Budget budget) {
    if (groups.isEmpty()) {
      return Map.of();
    }
    Map<OccupancyResource, Set<String>> result = new HashMap<>();
    for (var group : groups.entrySet()) {
      var expected = group.getValue();
      // 本轮临时表逐项销账。只保留核验成功后要发布的不可变名单，避免再为每条共享边建一份集合。
      var owners = Set.copyOf(expected.keySet());
      for (var claim : manager.claimsOn(group.getKey())) {
        budget.check();
        var required = expected.remove(claim.trainName());
        // 正式窗口可比制动终点更远，另一已登记成员可能只持有前瞻窗口。其身份和整批顺序由共享门控核对。
        if (required == null
            && !owners.contains(claim.trainName())
            && manager.sectionMember(group.getKey(), claim.trainName())) {
          continue;
        }
        if (required == null
            || (claim.role() != ClaimRole.MOVEMENT_REQUIRED
                && (required
                    || (claim.role() != ClaimRole.PHYSICAL_FOOTPRINT
                        && claim.role() != ClaimRole.PROTECTIVE_RETAIN
                        && !(claim.role() == ClaimRole.HOLD_ONLY
                            && manager.sectionMember(group.getKey(), claim.trainName())))))) {
          throw new IllegalArgumentException("shared-conflict " + group.getKey().key());
        }
      }
      if (!expected.isEmpty()) {
        throw new IllegalArgumentException(
            "shared-missing " + group.getKey().key() + " " + expected.keySet());
      }
      result.put(group.getKey(), owners);
    }
    return result;
  }

  private int edgeAt(double distance) {
    return SectionPlan.edgeAt(ends, distance);
  }

  void publish(Batch batch) {
    current = Optional.of(batch);
    shared += batch.shared();
    cleared += batch.cleared();
    frames++;
  }

  void invalidate() {
    current = Optional.empty();
  }

  Optional<Batch> current() {
    return current;
  }

  /** 只有本轮已提交的正限速可送入原控车链。回调可能同步使整批失效，不能继续控制下一列。 */
  boolean apply(
      Batch batch,
      SimpleOccupancyManager manager,
      long tick,
      TrainObservations.Budget budget,
      Control control) {
    if (batch.sequence() != tick || tick <= consumed || !valid(batch, manager, budget)) {
      return false;
    }
    consumed = tick;
    for (var grant : batch.grants()) {
      if (!valid(batch, manager, budget)) {
        return false;
      }
      if (grant.capBps().isPresent()) {
        var status = control.tighten(grant, grant.capBps().getAsDouble());
        if (status == Tightening.UNAVAILABLE) {
          return false;
        }
        if (status == Tightening.LOWERED) {
          writes++;
        }
      }
    }
    return valid(batch, manager, budget);
  }

  private boolean valid(
      Batch batch, SimpleOccupancyManager manager, TrainObservations.Budget budget) {
    budget.check();
    long age = budget.clock().getAsLong() - batch.sampledAt();
    return current.orElse(null) == batch
        && age >= 0
        && age < BrakeTrial.MAX_GAP_NANOS
        && manager.version() == batch.version();
  }

  record Stats(long frames, long shared, long cleared, long writes) {}

  Stats stats() {
    return new Stats(frames, shared, cleared, writes);
  }
}
