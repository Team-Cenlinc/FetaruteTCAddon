package org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 构建报告里的文案：冲突摘要与明细、取消班次的归组说明。
 *
 * <p>从 {@link TimetableBuilder} 抽出来只有一个理由：builder 要回答"表是什么"，不该同时负责"怎么把它说给人听"。 时刻一律走 {@link
 * TimetableCsvExporter#clock}，跨零点带 +1、早于零点带 -1。
 */
public final class TimetableBuildReportText {

  /** 取消班次的警告里最多列出多少个时刻。 */
  static final int DROPPED_TIMES_IN_WARNING = 6;

  private TimetableBuildReportText() {}

  /** "目标间隔 300s 有 N 处冲突（区间 x、站台 y）"。 */
  public static String summarizeConflicts(
      TimetableConflictChecker.Report report, int targetHeadway) {
    StringBuilder kinds = new StringBuilder();
    report
        .countByKind()
        .forEach(
            (kind, count) -> {
              if (kinds.length() > 0) {
                kinds.append("、");
              }
              kinds.append(describe(kind)).append(' ').append(count);
            });
    return "目标间隔 " + targetHeadway + "s 有 " + report.conflicts().size() + " 处冲突（" + kinds + "）";
  }

  /** 目标间隔下"运行时也让不掉"的那些：这才是判定不可行的量。 */
  public static String summarizeUnabsorbable(
      List<ConflictAbsorption.Residual> unabsorbable, int targetHeadway) {
    StringBuilder reasons = new StringBuilder();
    ConflictAbsorption.countByVerdict(unabsorbable)
        .forEach(
            (verdict, count) -> {
              if (reasons.length() > 0) {
                reasons.append("、");
              }
              reasons.append(describe(verdict)).append(' ').append(count);
            });
    return "目标间隔 " + targetHeadway + "s 有 " + unabsorbable.size() + " 处运行时让不掉的冲突（" + reasons + "）";
  }

  /**
   * 残余两行：可吸收的与不可吸收的。
   *
   * @param absorbable 可吸收残余
   * @param unabsorbable 不可吸收残余
   * @param holdMaxSeconds 站台扣留上限：用来区分让车发生在站台还是资源前
   * @param serviceStartSecondOfDay 零点，明细里的相对秒换算成时钟用
   * @param detailLimit 明细最多列几条
   */
  public static List<String> describeResiduals(
      List<ConflictAbsorption.Residual> absorbable,
      List<ConflictAbsorption.Residual> unabsorbable,
      int holdMaxSeconds,
      int serviceStartSecondOfDay,
      int detailLimit) {
    List<String> out = new ArrayList<>();
    if (absorbable.isEmpty() && unabsorbable.isEmpty()) {
      return out;
    }
    if (!absorbable.isEmpty()) {
      int longest =
          absorbable.stream().mapToInt(ConflictAbsorption.Residual::waitSeconds).max().orElse(0);
      long beyondHold = absorbable.stream().filter(r -> r.waitSeconds() > holdMaxSeconds).count();
      long trips = absorbable.stream().map(ConflictAbsorption.Residual::mover).distinct().count();
      out.add(
          String.format(
              Locale.ROOT,
              "  残余冲突: %d 处可吸收（最长预计等待 %ds；其中 %d 处超过 hold-max %ds，运行时在资源前等；涉及 %d 班）",
              absorbable.size(),
              longest,
              beyondHold,
              holdMaxSeconds,
              trips));
      int shown = Math.min(absorbable.size(), Math.max(0, detailLimit));
      for (int i = 0; i < shown; i++) {
        ConflictAbsorption.Residual residual = absorbable.get(i);
        out.add(
            String.format(
                Locale.ROOT,
                "    · %s 等 %ds 于 %s（%s）",
                residual.mover(),
                residual.waitSeconds(),
                waitingPointText(residual),
                residual.conflict().resource()));
      }
      if (absorbable.size() > shown) {
        out.add("    · … 另有 " + (absorbable.size() - shown) + " 处");
      }
    }
    if (!unabsorbable.isEmpty()) {
      StringBuilder reasons = new StringBuilder();
      ConflictAbsorption.countByVerdict(unabsorbable)
          .forEach(
              (verdict, count) -> {
                if (reasons.length() > 0) {
                  reasons.append(" / ");
                }
                reasons.append(describe(verdict)).append(' ').append(count);
              });
      out.add(String.format(Locale.ROOT, "  不可吸收: %d 处（%s）", unabsorbable.size(), reasons));
    }
    return out;
  }

  /** 第三层选了哪些 δ；一个都没选时说清楚"评估过但没有更好的"，而不是默不作声。 */
  public static List<String> describeResourcePhases(List<String> resourceNotes) {
    if (resourceNotes == null || resourceNotes.isEmpty()) {
      return List.of();
    }
    List<String> out = new ArrayList<>();
    out.add("  资源相位: " + resourceNotes.get(0));
    for (int i = 1; i < resourceNotes.size(); i++) {
      out.add("    · " + resourceNotes.get(i));
    }
    return out;
  }

  /**
   * 往返对余数：<b>只报告，不参与决策</b>。
   *
   * <p>余数与冲突数没有稳定关系：余数小的间隔可能冲突很多，余数大的反而可能一处没有。 据它跳档会跳掉本来干净的间隔， 所以这一行是给人看的，不是给搜索用的。
   */
  public static List<String> describeResidues(List<PhasePlanner.Residue> residues) {
    if (residues == null || residues.isEmpty()) {
      return List.of();
    }
    List<String> out = new ArrayList<>();
    for (PhasePlanner.Residue residue : residues) {
      out.add(
          String.format(
              Locale.ROOT,
              "  往返对 %s / %s：走行 %d + 折返 %d ≡ %ds（间隔 %d）",
              residue.forwardKey(),
              residue.reverseKey(),
              residue.runSeconds(),
              residue.turnaroundSeconds(),
              residue.residue(),
              residue.intervalSeconds()));
    }
    return out;
  }

  /** 判决的中文说法。 */
  /** 让车点的显示：空串是车库，缺席是判不出——两者不是一回事，报告里别混成一句。 */
  private static String waitingPointText(ConflictAbsorption.Residual residual) {
    return residual
        .waitingPoint()
        .map(group -> group.isBlank() ? "车库" : group)
        .orElse("资源前（让车点判不出）");
  }

  private static String describe(ConflictAbsorption.Verdict verdict) {
    return switch (verdict) {
      case ABSORBABLE -> "可吸收";
      case EXTERNAL -> "邻表";
      case STUB_TERMINAL -> "容量 1 端点";
      case ORDER_REVERSAL -> "同股道越行";
      case OVER_MAX_WAIT -> "超过 max-wait";
      case NO_WAITING_CAPACITY -> "让车点无容量";
      case CHAIN_TOO_DEEP -> "顺推超限";
    };
  }

  /** 冲突明细，最多列前几条；相对秒数换算成当日时钟。 */
  public static List<String> describeConflicts(
      TimetableConflictChecker.Report report, int serviceStartSecondOfDay) {
    List<String> out = new ArrayList<>();
    int shown = Math.min(report.conflicts().size(), TimetableBuildResult.CONFLICT_DETAIL_LIMIT);
    for (int i = 0; i < shown; i++) {
      out.add(
          "  · "
              + report
                  .conflicts()
                  .get(i)
                  .describe(
                      seconds -> TimetableCsvExporter.clock(serviceStartSecondOfDay + seconds)));
    }
    if (report.conflicts().size() > shown) {
      out.add("  · … 另有 " + (report.conflicts().size() - shown) + " 处");
    }
    return out;
  }

  /**
   * 严格模式取消的一班："车次 X（route R 名义 HH:mm:ss 发车）：[判决] 后车 等 Ns 于 让车点：冲突明细"。
   *
   * @param tripCode 目标间隔原表（一班都没取消时）里这一班的车次号
   * @param routeCode 所属 route
   * @param departureText 名义发车时刻
   * @param cause 让它取消的那处残余
   * @param serviceStartSecondOfDay 计划窗口起点（冲突时刻换算成当日时钟）
   */
  public static String describeCancelled(
      String tripCode,
      String routeCode,
      String departureText,
      ConflictAbsorption.Residual cause,
      int serviceStartSecondOfDay) {
    return String.format(
        Locale.ROOT,
        "  · 车次 %s（route %s 名义 %s 发车）：[%s] %s 等 %ds 于 %s：%s",
        tripCode,
        routeCode,
        departureText,
        describe(cause.verdict()),
        cause.mover(),
        cause.waitSeconds(),
        waitingPointText(cause),
        cause
            .conflict()
            .describe(seconds -> TimetableCsvExporter.clock(serviceStartSecondOfDay + seconds)));
  }

  /**
   * 构建失败时的残余明细：只列让不掉的那些。先按判决、再按让车点汇总（同一判决里多的在前，同数按名字），然后给前几条明细。
   *
   * <p>可吸收的冲突运行时自己会让，列出来只会把真正卡住的那几处淹没。
   */
  public static List<String> describeUnabsorbable(
      List<ConflictAbsorption.Residual> unabsorbable, int serviceStartSecondOfDay) {
    List<String> out = new ArrayList<>();
    if (unabsorbable == null || unabsorbable.isEmpty()) {
      return out;
    }
    out.add("  让不掉的冲突按判决与让车点：");
    Map<ConflictAbsorption.Verdict, Map<String, Integer>> byVerdict =
        new java.util.EnumMap<>(ConflictAbsorption.Verdict.class);
    for (ConflictAbsorption.Residual residual : unabsorbable) {
      byVerdict
          .computeIfAbsent(residual.verdict(), verdict -> new java.util.TreeMap<>())
          .merge(waitingPointText(residual), 1, Integer::sum);
    }
    byVerdict.forEach(
        (verdict, byPoint) -> {
          List<Map.Entry<String, Integer>> points = new ArrayList<>(byPoint.entrySet());
          points.sort(Map.Entry.<String, Integer>comparingByValue().reversed());
          StringBuilder text = new StringBuilder();
          int total = 0;
          for (Map.Entry<String, Integer> point : points) {
            if (text.length() > 0) {
              text.append("、");
            }
            text.append(point.getKey()).append(' ').append(point.getValue());
            total += point.getValue();
          }
          out.add("  · " + describe(verdict) + " " + total + " 处：" + text);
        });
    int shown = Math.min(unabsorbable.size(), TimetableBuildResult.CONFLICT_DETAIL_LIMIT);
    for (int i = 0; i < shown; i++) {
      ConflictAbsorption.Residual residual = unabsorbable.get(i);
      out.add(
          String.format(
              Locale.ROOT,
              "  · [%s] %s 等 %ds 于 %s：%s",
              describe(residual.verdict()),
              residual.mover(),
              residual.waitSeconds(),
              waitingPointText(residual),
              residual
                  .conflict()
                  .describe(
                      seconds -> TimetableCsvExporter.clock(serviceStartSecondOfDay + seconds))));
    }
    if (unabsorbable.size() > shown) {
      out.add("  · … 另有 " + (unabsorbable.size() - shown) + " 处");
    }
    return out;
  }

  /** 取消的班次按 route + 原因归组，每组列出前几个时刻。 */
  public static List<String> describeDropped(List<TimetableBuildResult.DroppedTrip> dropped) {
    Map<String, List<TimetableBuildResult.DroppedTrip>> groups = new LinkedHashMap<>();
    for (TimetableBuildResult.DroppedTrip trip : dropped) {
      groups
          .computeIfAbsent(trip.routeCode() + "|" + trip.reason(), key -> new ArrayList<>())
          .add(trip);
    }
    List<String> out = new ArrayList<>(groups.size());
    for (List<TimetableBuildResult.DroppedTrip> group : groups.values()) {
      TimetableBuildResult.DroppedTrip first = group.get(0);
      StringBuilder times = new StringBuilder();
      for (int i = 0; i < Math.min(group.size(), DROPPED_TIMES_IN_WARNING); i++) {
        if (i > 0) {
          times.append(", ");
        }
        times.append(group.get(i).departureText());
      }
      if (group.size() > DROPPED_TIMES_IN_WARNING) {
        times.append(" …");
      }
      out.add(
          String.format(
              Locale.ROOT,
              "route %s 取消 %d 班（%s）: %s",
              first.routeCode(),
              group.size(),
              describe(first.reason()),
              times));
    }
    return out;
  }

  /**
   * 报告里"取消班次"一行的计数：总数后按原因分类写，原因按枚举顺序，缺的原因不写。
   *
   * @return 如 {@code "5（起终点缺出库/回库线路 2、严格模式取消让不掉的 3，详见下方警告）"}
   */
  public static String describeDroppedCount(List<TimetableBuildResult.DroppedTrip> dropped) {
    Map<VehicleDutyPlanner.UnassignedReason, Integer> byReason =
        new java.util.EnumMap<>(VehicleDutyPlanner.UnassignedReason.class);
    for (TimetableBuildResult.DroppedTrip trip : dropped) {
      byReason.merge(trip.reason(), 1, Integer::sum);
    }
    // 起点缺出库、终点缺回库两种合在一起写，与从前的说法一致。
    int access =
        byReason.getOrDefault(VehicleDutyPlanner.UnassignedReason.NO_CREATE_ACCESS, 0)
            + byReason.getOrDefault(VehicleDutyPlanner.UnassignedReason.NO_RETURN_ACCESS, 0);
    List<String> parts = new ArrayList<>();
    if (access > 0) {
      parts.add("起终点缺出库/回库线路 " + access);
    }
    byReason.forEach(
        (reason, count) -> {
          String label =
              switch (reason) {
                case NO_CREATE_ACCESS, NO_RETURN_ACCESS -> null;
                case EXCEEDS_DUTY_LIMITS -> "单班超出交路时长上限";
                case STUB_SATURATED -> "端点排队或让车累计超限";
                case CONSIST_MISMATCH -> "车型不许跑";
                case CONFLICT_CANCELLED -> "严格模式取消让不掉的";
                case DECOUPLE_NO_VEHICLE -> "解编派生却没有解下的车";
                case DECOUPLE_STRANDED -> "解下的车回不了库";
              };
          if (label != null) {
            parts.add(label + " " + count);
          }
        });
    return dropped.size() + "（" + String.join("、", parts) + "，详见下方警告）";
  }

  public static String describe(TimetableConflictChecker.Kind kind) {
    return switch (kind) {
      case TRACK -> "区间";
      case PLATFORM -> "站台";
      case SINGLE_LINE -> "单线对向";
      case JUNCTION -> "道岔";
    };
  }

  public static String describe(VehicleDutyPlanner.UnassignedReason reason) {
    return switch (reason) {
      case NO_CREATE_ACCESS -> "起点没有 CREATE 线路，也没有接得上的待命车";
      case NO_RETURN_ACCESS -> "终点没有 RETURN 线路，后面也接不上能回库的班次";
      case EXCEEDS_DUTY_LIMITS -> "单独一班连同出库、回库走行就超过交路时长上限";
      case STUB_SATURATED -> "端点排队或让车累计超限，等到能发车时交路已超上限或越过计划窗口";
      case CONSIST_MISMATCH -> "起点有车在等，但车型都不许跑这一班，也没有能出许可车型的出库线路";
      case CONFLICT_CANCELLED -> "严格模式下这一班卷进让不掉的冲突，按 --max-cancel 取消";
      case DECOUPLE_NO_VEHICLE -> "解编派生的班次：解编它的那一班主干没派上车，或解下的车赶不上";
      case DECOUPLE_STRANDED -> "解编：切下的车就地待命或回库，但解编站没有能回库的线路、也没有班次接它（须改写法）";
    };
  }

  /** 让车一行："让车: N 处已写进表（涉及 M 班，最长 +Xs，--max-wait Ys；对邻表 K 处）"。 */
  public static String describeYields(List<TripYield> yields, int maxWaitSeconds) {
    if (maxWaitSeconds <= 0) {
      return "让车: 关闭（--max-wait 0），冲突原样上报";
    }
    if (yields == null || yields.isEmpty()) {
      return "让车: 无（--max-wait " + maxWaitSeconds + "s）";
    }
    long external = yields.stream().filter(TripYield::external).count();
    Map<TimetableConflictChecker.Kind, Integer> byKind = new LinkedHashMap<>();
    for (TripYield yield : yields) {
      byKind.merge(yield.kind(), 1, Integer::sum);
    }
    StringBuilder kinds = new StringBuilder();
    byKind.forEach(
        (kind, count) -> {
          if (kinds.length() > 0) {
            kinds.append("、");
          }
          kinds.append(describe(kind)).append(' ').append(count);
        });
    return String.format(
        Locale.ROOT,
        "让车: %d 处已写进表（涉及 %d 班，最长 +%ds，--max-wait %ds）%s；%s",
        yields.size(),
        TripYield.movedCount(yields),
        TripYield.maxWait(yields),
        maxWaitSeconds,
        external > 0 ? "，其中对邻表让车 " + external + " 处" : "",
        kinds);
  }

  /** 让车明细，最多前几条："· 站台 platform:OP:S:A:1: RA-002 让 D001 +40s（05:05:00）"。 */
  public static List<String> describeYieldDetails(
      List<TripYield> yields, int serviceStartSecondOfDay, int limit) {
    List<String> out = new ArrayList<>();
    if (yields == null || yields.isEmpty()) {
      return out;
    }
    int shown = Math.min(yields.size(), Math.max(0, limit));
    for (int i = 0; i < shown; i++) {
      TripYield yield = yields.get(i);
      out.add(
          String.format(
              Locale.ROOT,
              "· %s %s: %s 让 %s +%ds（%s）",
              describe(yield.kind()),
              yield.resource(),
              yield.second(),
              yield.firstOwner().map(owner -> owner + " " + yield.first()).orElse(yield.first()),
              yield.waitSeconds(),
              TimetableCsvExporter.clock(serviceStartSecondOfDay + yield.atSeconds())));
    }
    if (yields.size() > shown) {
      out.add("· … 另有 " + (yields.size() - shown) + " 处");
    }
    return out;
  }

  /** 每个交路组一行：目标间隔（来源）→ 实际间隔。 */
  public static List<String> describeGroups(
      List<TimetableBuildResult.GroupInterval> intervals, Map<String, String> sources) {
    List<String> out = new ArrayList<>();
    for (TimetableBuildResult.GroupInterval interval : intervals) {
      String source = sources == null ? null : sources.get(interval.group());
      out.add(
          "交路组 "
              + interval.group()
              + ": 每方向 "
              + interval.targetSeconds()
              + "s"
              + (source == null ? "" : "（" + source + "）")
              + (interval.effectiveSeconds() != interval.targetSeconds()
                  ? " → 放宽到 " + interval.effectiveSeconds() + "s"
                  : ""));
    }
    return out;
  }

  /** 共用起点上的合成间隔：大小交路交错得好不好，看这一行。 */
  public static List<String> describeInterleaves(List<PhasePlanner.Interleave> interleaves) {
    List<String> out = new ArrayList<>();
    for (PhasePlanner.Interleave interleave : interleaves) {
      out.add(
          String.format(
              Locale.ROOT,
              "合成间隔 %s: %d 班，相邻 min %ds / med %ds / max %ds",
              interleave.originGroup(),
              interleave.departures(),
              interleave.minGap(),
              interleave.medianGap(),
              interleave.maxGap()));
    }
    return out;
  }

  /** 交路形状："跑 N 班的交路 M 条"，出入库班配得多不多看这一行。 */
  public static String describeDutyShapes(List<TimetableBuildResult.DutyShape> shapes) {
    if (shapes == null || shapes.isEmpty()) {
      return "交路形状: 无";
    }
    StringBuilder text = new StringBuilder("交路形状: ");
    for (int i = 0; i < shapes.size(); i++) {
      if (i > 0) {
        text.append("，");
      }
      text.append(shapes.get(i).trips())
          .append(" 班 × ")
          .append(shapes.get(i).duties())
          .append(" 条");
    }
    return text.toString();
  }

  /**
   * 「瓶颈」一节：最忙一小时里闭塞时间占用最高的几个资源，每次占用的组成，以及最紧的一个要省多少才轮到下一个。
   *
   * <p>占用率是按现有班次结构等比压缩的余地（见 {@link CapacityReport}）：最紧的资源占 U，所有间隔最多压到现在的 U 倍；超过 100% 是表上已有闭塞时间重叠。
   *
   * @param report 瓶颈报告
   * @param serviceStartSecondOfDay 计划窗口起点（日内秒），把相对时刻换成钟点
   * @return 报告行；没有可报的资源时为空
   */
  public static List<String> describeBottlenecks(
      CapacityReport.Report report, int serviceStartSecondOfDay) {
    List<String> out = new ArrayList<>();
    if (report == null || report.top().isEmpty()) {
      return out;
    }
    List<CapacityReport.Bottleneck> bottlenecks = report.top();
    out.add("瓶颈（最忙一小时的闭塞时间占用，各小时一样忙时取最早；按现有班次结构等比压缩，最紧的资源先占满）:");
    for (CapacityReport.Bottleneck one : bottlenecks) {
      out.add(
          String.format(
              Locale.ROOT,
              "  %s  %.0f%%（%s 起 %d 次，每次 %.0fs：%s）%s",
              resourceLabel(one),
              one.utilization() * 100.0D,
              TimetableCsvExporter.clock(serviceStartSecondOfDay + one.peakStartSeconds()),
              one.passes(),
              one.perPassSeconds(),
              composition(one),
              one.occupationOnly() ? "（有一部分按占用区间）" : ""));
    }
    CapacityReport.Bottleneck top = bottlenecks.get(0);
    StringBuilder verdict = new StringBuilder("  最紧的是 ").append(resourceLabel(top)).append("：");
    if (top.utilization() > 1.0D) {
      verdict.append("超过 100%，表上已有车次的闭塞时间重叠，运行时会在这里减速或等待");
    } else {
      verdict.append(String.format(Locale.ROOT, "所有间隔最多压到现在的 %.0f%%", top.utilization() * 100.0D));
    }
    if (bottlenecks.size() > 1 && top.passes() > 0) {
      CapacityReport.Bottleneck next = bottlenecks.get(1);
      double perPass =
          (top.utilization() - next.utilization()) * CapacityReport.WINDOW_SECONDS / top.passes();
      verdict.append(
          String.format(
              Locale.ROOT,
              "；要降到第二紧（%s，%.0f%%），每次得少占 %.0fs",
              resourceLabel(next),
              next.utilization() * 100.0D,
              perPass));
    }
    out.add(verdict.toString());
    if (report.unplaced() > 0) {
      out.add("  另有 " + report.unplaced() + " 段动态站台停留定不下股道（没有计划股道），没有计入");
    }
    return out;
  }

  /** 资源键换成"种类 名称"：区间写两端节点。 */
  static String resourceLabel(CapacityReport.Bottleneck one) {
    String key = one.key();
    int colon = key.indexOf(':');
    String name = colon < 0 ? key : key.substring(colon + 1);
    if (key.startsWith("edge:")) {
      name = name.replace("~", " – ");
    }
    return describe(one.kind()) + " " + name;
  }

  /** 每次占用的组成，只列不为零的几项。 */
  private static String composition(CapacityReport.Bottleneck one) {
    List<String> parts = new ArrayList<>();
    addPart(parts, "进入前", one.approachSeconds());
    addPart(
        parts,
        one.kind() == TimetableConflictChecker.Kind.PLATFORM ? "占用（含停站）" : "占用",
        one.occupySeconds());
    addPart(parts, "出清", one.clearSeconds());
    addPart(parts, "折返与待命", one.standSeconds());
    return String.join(" + ", parts);
  }

  private static void addPart(List<String> parts, String label, double seconds) {
    if (seconds >= 0.5D) {
      parts.add(String.format(Locale.ROOT, "%s %.0f", label, seconds));
    }
  }

  /**
   * 搜索失败的文案：放宽到上限仍没有周期层排得开、完整构建也干净的间隔时，点名让不掉的冲突最多的资源。
   *
   * @param conflictsAtTarget 目标间隔下让不掉的那些冲突（可吸收的运行时自己会让，点名它们会指错地方）
   */
  /** 降低间隔裕量就排得开时的提示：给出试到的最大可行值，不替用户改。 */
  public static String separationHint(int currentSeconds, int feasibleSeconds) {
    return "提示：间隔裕量从 "
        + currentSeconds
        + "s 降到 "
        + feasibleSeconds
        + "s 时，同样的间隔与参数可以排开（已按 "
        + feasibleSeconds
        + "s 完整构建确认，没有让不掉的冲突）；要用就带 --separation "
        + feasibleSeconds
        + " 重排";
  }

  /**
   * 采用了某一档软余量时的说明：配置值、采用的档、比它大而被退回的档各自因为什么，以及这一档靠放宽才通过时放宽了什么。
   *
   * @param configured 配置的软余量（秒）
   * @param step 采用的档（秒）
   * @param rejected 被退回的档及原因（{@code TimetableBuilder#chooseSoftMargin}），没有时为空
   * @param allowance 放宽了什么（{@code TimetableBuilder#fleetAllowance}）
   * @param atRelaxedIntervals 这一档是按不加缓冲时放宽后的间隔编的
   */
  public static String softMarginNote(
      int configured,
      int step,
      List<String> rejected,
      Optional<String> allowance,
      boolean atRelaxedIntervals) {
    StringBuilder out = new StringBuilder("软余量 ").append(configured).append("s（周期层闭塞缓冲）：");
    if (!rejected.isEmpty()) {
      out.append(String.join("、", rejected)).append(" 比不留缓冲的表差、退回；");
    }
    out.append("采用 ").append(step).append("s 档");
    if (atRelaxedIntervals) {
      out.append("（按不留缓冲时放宽后的间隔编）");
    }
    out.append("，与不留缓冲的表逐项比过");
    if (allowance.isPresent()) {
      out.append("：按允许的范围放宽了").append(allowance.get()).append("；车数、间隔、让车、运营车现场等待、班距都不更差");
    } else {
      out.append("（间隔、取消、交路、车数、让车、运营车现场等待、班距都不更差）");
    }
    return out.toString();
  }

  /**
   * 不留缓冲的表排不出、加缓冲的那一档排得出时的说明：没有比较的基准，直接采用这一档，不算放宽。
   *
   * @param configured 配置的软余量（秒）
   * @param step 采用的档（秒）
   */
  public static String softMarginWithoutBaseline(int configured, int step) {
    return "软余量 " + configured + "s（周期层闭塞缓冲）：不留缓冲的表排不出，没有可比的基准；采用排得出的 " + step + "s 档（未逐项比较）";
  }

  /**
   * 各档都比不留缓冲的表差、改用不留缓冲的表时的提示。
   *
   * @param configured 配置的软余量（秒）
   * @param rejected 各档及原因（{@code TimetableBuilder#chooseSoftMargin}）
   */
  public static String softMarginFallback(int configured, List<String> rejected) {
    return "软余量 "
        + configured
        + "s（周期层闭塞缓冲）：各档都比不留缓冲的表差——"
        + String.join("、", rejected)
        + "；改用不留缓冲的表（前后车在闭塞分区上照常贴着排，前车稍一晚点后车更容易遇红灯）";
  }

  /** 降低间隔裕量也排不开时的提示：冲突不是裕量造成的。 */
  public static String separationHintNone(int currentSeconds, int lowestSeconds) {
    return "提示：间隔裕量从 "
        + currentSeconds
        + "s 一路降到 "
        + lowestSeconds
        + "s 也排不开，冲突与裕量无关，要从间隔、折返或站台股道上找原因";
  }

  /** 间隔由运行计划书的时段给定、不放宽时排不开的一句话。 */
  public static String describePlannedIntervalsFailure(
      TimetableConflictChecker.Report conflictsAtTarget) {
    return "间隔由运行计划书的时段给定，不放宽；让不掉的冲突集中在 "
        + String.join("、", conflictsAtTarget.topResources(3))
        + "。调整计划书里相关时段的间隔，或用 --strict 取消让不掉的班次";
  }

  public static String describeSearchFailure(
      int targetHeadway,
      int limitHeadway,
      int solveLimit,
      TimetableConflictChecker.Report conflictsAtTarget) {
    return "目标间隔 "
        + targetHeadway
        + "s 在放宽到 "
        + limitHeadway
        + "s 的范围内没有找到无冲突的间隔（周期层至多试 "
        + solveLimit
        + " 组间隔）；让不掉的冲突集中在 "
        + String.join("、", conflictsAtTarget.topResources(3))
        + "。检查单线区段、站台数量与折返时间";
  }
}
