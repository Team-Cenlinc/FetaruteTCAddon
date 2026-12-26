package org.fetarute.fetaruteTCAddon.inspector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.random.RandomGenerator;

/**
 * 一列车的作业单：抽出来的检查点，每点的毛病、敲过没有、怎么处置的。毛病只生成在单上的点。本类不依赖服务器对象。
 *
 * <p>除练习首列外，敲完不告诉好坏，撤防护时才按 {@link #tally} 结算。
 */
final class WorkOrder {

  /** 处置。 */
  enum Treatment {
    /** 没有处置。 */
    NONE,
    /** 就地处理。 */
    LOCAL,
    /** 扣修。 */
    REPAIR
  }

  /** 单上的一个点。 */
  static final class Entry {
    private final InspectionPoint point;
    private final Optional<Fault> fault;
    private boolean knocked;
    private Treatment treatment = Treatment.NONE;

    private Entry(InspectionPoint point, Optional<Fault> fault) {
      this.point = point;
      this.fault = fault;
    }

    InspectionPoint point() {
      return point;
    }

    Optional<Fault> fault() {
      return fault;
    }

    boolean knocked() {
      return knocked;
    }

    Treatment treatment() {
      return treatment;
    }

    /** 敲起来是什么声音。 */
    KnockSound sound() {
      return fault.map(Fault::sound).orElse(KnockSound.NORMAL);
    }
  }

  /** 一个点在复盘里的结果。 */
  enum Verdict {
    /** 判对：好点没处置，或毛病处置对了。 */
    RIGHT,
    /** 漏判：有毛病却放过、没敲，或一般毛病只就地处理。 */
    MISSED_FAULT,
    /** 误判：好点做了处置，或轻微毛病送了扣修。 */
    FALSE_CALL,
    /** 没敲的好点；防护超时代撤时没敲的点也算这一类（不计分）。 */
    SKIPPED
  }

  /**
   * 结算结果。
   *
   * @param knocked 敲过的点
   * @param local 正确就地处理数
   * @param repair 正确扣修数
   * @param missedPoints 漏检
   * @param missedFaults 漏判
   * @param falseCalls 误判
   */
  record Tally(
      int knocked, int local, int repair, int missedPoints, int missedFaults, int falseCalls) {
    /** 每处故障只按最终处置计一次。 */
    int handled() {
      return local + repair;
    }
  }

  private static final double GLOW_RADIUS_SQUARED = 0.31 * 0.31;
  private static final double MIN_SIGHT_COS = Math.cos(Math.toRadians(30.0));

  private final List<Entry> entries;
  private final List<InspectionPoint> points;

  private WorkOrder(List<Entry> entries) {
    this.entries = List.copyOf(entries);
    this.points = this.entries.stream().map(Entry::point).toList();
  }

  /** 作业与复盘共享固定点位，车厢挡住点击时不用逐次复制。 */
  List<InspectionPoint> points() {
    return points;
  }

  /**
   * 抽一张作业单：两侧都有点，这样必须绕车一圈；单太小或只有一侧时能抽多少抽多少。
   *
   * @param pool 点池
   * @param count 要抽几个点
   * @param faultRate 这张单有一处毛病的概率
   * @param generalRatio 有毛病时是一般毛病的比例
   * @param random 随机数
   */
  static WorkOrder draw(
      List<InspectionPoint> pool,
      int count,
      double faultRate,
      double generalRatio,
      RandomGenerator random) {
    List<InspectionPoint> left = new ArrayList<>();
    List<InspectionPoint> right = new ArrayList<>();
    for (InspectionPoint point : pool) {
      (point.left() ? left : right).add(point);
    }
    Collections.shuffle(left, randomOf(random));
    Collections.shuffle(right, randomOf(random));
    int wanted = Math.min(count, pool.size());
    int fromLeft = Math.min(left.size(), Math.max(wanted - right.size(), wanted / 2));
    List<InspectionPoint> chosen = new ArrayList<>(left.subList(0, fromLeft));
    chosen.addAll(right.subList(0, Math.min(right.size(), wanted - fromLeft)));
    Optional<Pick> pick =
        random.nextDouble() < faultRate
            ? pickFault(chosen, random.nextDouble() < generalRatio, random)
            : Optional.empty();
    List<Entry> entries = new ArrayList<>(chosen.size());
    for (int i = 0; i < chosen.size(); i++) {
      int index = i;
      entries.add(
          new Entry(chosen.get(i), pick.filter(found -> found.index() == index).map(Pick::fault)));
    }
    return new WorkOrder(entries);
  }

  /** 练习首列沿首车左侧从前往后示范三种声音。点数上限和下限仍受本次作业窗口约束。 */
  static WorkOrder lesson(List<InspectionPoint> pool, int available, int minimum) {
    int count = Math.min(pool.size(), Math.min(available, Math.max(3, minimum)));
    List<Entry> entries = new ArrayList<>(count);
    boolean loose = false;
    boolean damaged = false;
    for (InspectionPoint point : pool.subList(0, count)) {
      Optional<Fault> fault = Optional.empty();
      if (!loose && point.kind() == InspectionPoint.Kind.UNDERFRAME) {
        fault = Optional.of(Fault.LOOSE_EQUIPMENT);
        loose = true;
      } else if (!damaged && !entries.isEmpty() && point.kind() == InspectionPoint.Kind.BOGIE) {
        fault = Optional.of(Fault.WHEEL_FLAT);
        damaged = true;
      }
      entries.add(new Entry(point, fault));
    }
    return new WorkOrder(entries);
  }

  /** 按给定的点与毛病造一张单（测试用）。 */
  static WorkOrder of(List<InspectionPoint> points, List<Optional<Fault>> faults) {
    List<Entry> entries = new ArrayList<>(points.size());
    for (int i = 0; i < points.size(); i++) {
      entries.add(new Entry(points.get(i), faults.get(i)));
    }
    return new WorkOrder(entries);
  }

  private record Pick(int index, Fault fault) {}

  /** 在单上挑一个放得下这种轻重毛病的点；要一般毛病却都放不下时退成轻微。 */
  private static Optional<Pick> pickFault(
      List<InspectionPoint> chosen, boolean general, RandomGenerator random) {
    Fault.Severity[] order =
        general
            ? new Fault.Severity[] {Fault.Severity.GENERAL, Fault.Severity.MINOR}
            : new Fault.Severity[] {Fault.Severity.MINOR};
    for (Fault.Severity severity : order) {
      List<Pick> candidates = new ArrayList<>();
      for (int i = 0; i < chosen.size(); i++) {
        for (Fault fault : Fault.of(severity, chosen.get(i).kind())) {
          candidates.add(new Pick(i, fault));
        }
      }
      if (!candidates.isEmpty()) {
        return Optional.of(candidates.get(random.nextInt(candidates.size())));
      }
    }
    return Optional.empty();
  }

  private static java.util.Random randomOf(RandomGenerator random) {
    return new java.util.Random(random.nextLong());
  }

  List<Entry> entries() {
    return entries;
  }

  int size() {
    return entries.size();
  }

  int knockedCount() {
    return (int) entries.stream().filter(Entry::knocked).count();
  }

  /** 敲完一个点。 */
  void knock(int index) {
    entries.get(index).knocked = true;
  }

  /** 处置一个点。没敲过的不能处置，已处置过的不能再改。 */
  boolean treat(int index, Treatment treatment) {
    Entry entry = entries.get(index);
    if (!entry.knocked || entry.treatment != Treatment.NONE || treatment == Treatment.NONE) {
      return false;
    }
    entry.treatment = treatment;
    return true;
  }

  /**
   * 结算。
   *
   * @param timedOut 防护超时、由系统代撤：没敲的点不记漏检，也不算漏判
   */
  Tally tally(boolean timedOut) {
    int knocked = 0;
    int local = 0;
    int repair = 0;
    int missedPoints = 0;
    int missedFaults = 0;
    int falseCalls = 0;
    for (Entry entry : entries) {
      if (entry.knocked) {
        knocked++;
      } else if (timedOut) {
        continue;
      } else {
        missedPoints++;
      }
      switch (verdictOf(entry, timedOut)) {
        case MISSED_FAULT -> missedFaults++;
        case FALSE_CALL -> falseCalls++;
        case RIGHT -> {
          if (entry.treatment == Treatment.LOCAL) {
            local++;
          } else if (entry.treatment == Treatment.REPAIR) {
            repair++;
          }
        }
        case SKIPPED -> {}
      }
    }
    return new Tally(knocked, local, repair, missedPoints, missedFaults, falseCalls);
  }

  /**
   * 每个点的复盘结果，与 {@link #tally} 同一口径。
   *
   * @param timedOut 防护超时、由系统代撤：没敲的点都算 {@link Verdict#SKIPPED}
   */
  List<Verdict> verdicts(boolean timedOut) {
    List<Verdict> out = new ArrayList<>(entries.size());
    for (Entry entry : entries) {
      out.add(verdictOf(entry, timedOut));
    }
    return List.copyOf(out);
  }

  private static Verdict verdictOf(Entry entry, boolean timedOut) {
    Optional<Fault> fault = entry.fault;
    if (!entry.knocked && (timedOut || fault.isEmpty())) {
      return Verdict.SKIPPED;
    }
    return switch (entry.treatment) {
      case NONE -> fault.isPresent() ? Verdict.MISSED_FAULT : Verdict.RIGHT;
      case LOCAL -> fault.isEmpty()
          ? Verdict.FALSE_CALL
          : fault.get().severity() == Fault.Severity.MINOR ? Verdict.RIGHT : Verdict.MISSED_FAULT;
      case REPAIR -> fault.isPresent() && fault.get().severity() == Fault.Severity.GENERAL
          ? Verdict.RIGHT
          : Verdict.FALSE_CALL;
    };
  }

  /**
   * 从准星选点。斜看时前方的透明交互箱可能挡住后方的小方块，所以先比较瞄准的亮点，再考虑客户端报的实体，最后才用近处的 30 度容错。
   *
   * <p>用射线到点心的垂距覆盖边长 0.35 格的发光方块（半对角线约 0.303 格）。瞄准远点时保留目标，由调用方提示靠近，避免误敲邻点。
   */
  static OptionalInt inSight(
      List<InspectionPoint> points,
      InspectorWorld.PlayerSpot player,
      InspectorConfig settings,
      OptionalInt direct) {
    InspectorWorld.Spot eye = player.eye();
    int best = -1;
    double bestCos = MIN_SIGHT_COS;
    double bestSquared = Double.POSITIVE_INFINITY;
    boolean precise = false;
    for (int i = 0; i < points.size(); i++) {
      InspectionPoint point = points.get(i);
      InspectorWorld.Spot spot = point.spot();
      if (!eye.world().equals(spot.world())) {
        continue;
      }
      double dx = spot.x() - eye.x();
      double dy = spot.y() - eye.y();
      double dz = spot.z() - eye.z();
      double along = dx * player.lookX() + dy * player.lookY() + dz * player.lookZ();
      double squared = dx * dx + dy * dy + dz * dz;
      if (along <= 0 && squared > 0) {
        continue;
      }
      if (squared - along * along <= GLOW_RADIUS_SQUARED) {
        // 两个亮点在画面里重合时，保留眼前的那个，防止远处的点抢走近点。
        if (!precise || squared < bestSquared) {
          best = i;
          bestSquared = squared;
          precise = true;
        }
        continue;
      }
      if (precise || direct.isPresent() || !InspectionPoint.withinReach(eye, spot, settings)) {
        continue;
      }
      double cos = along / Math.sqrt(squared);
      if (cos < MIN_SIGHT_COS) {
        continue;
      }
      // 同一视线上不同距离的点算出的余弦可能相差几个舍入位。
      double delta = cos - bestCos;
      if (delta > 1e-9 || (Math.abs(delta) <= 1e-9 && squared < bestSquared)) {
        best = i;
        bestCos = cos;
        bestSquared = squared;
      }
    }
    return best < 0 ? direct : OptionalInt.of(best);
  }
}
