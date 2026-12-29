package org.fetarute.fetaruteTCAddon.drive.hud;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverDirective;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SectionIndication;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.drive.cab.AirSystem;
import org.fetarute.fetaruteTCAddon.drive.cab.BrakePipe;
import org.fetarute.fetaruteTCAddon.drive.cab.CabConfig;
import org.fetarute.fetaruteTCAddon.drive.cab.CabFault;
import org.fetarute.fetaruteTCAddon.drive.cab.CabFaults;
import org.fetarute.fetaruteTCAddon.drive.cab.CabSystems;
import org.fetarute.fetaruteTCAddon.drive.cab.Vigilance;
import org.fetarute.fetaruteTCAddon.drive.driver.CabChange;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverGuidance;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverLink;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverNextTrip;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverPass;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverProtection;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverSchedule;
import org.fetarute.fetaruteTCAddon.drive.energy.SuperCapacitor;
import org.fetarute.fetaruteTCAddon.drive.session.DriveSession;

/**
 * 驾驶员侧边栏的内容：只放持续变化、行车中要随时看的状态——车门，simulation 级再加风压（机车含制动管，电制动出力时标“再生”）、警惕装置、
 * 当前故障与门旁路；驾驶调度列车时最上面加车次、行车许可、车站、表定时刻、下一通过站与实时评分，折返换端时加换端一行，信号楼下了越站令时加调度命令一行。
 *
 * <p>车站一行平时显示下一站，进站时换成离停车点的距离，停妥后显示停站阶段。计分板不会被别的插件的动作栏消息顶掉，所以车站信息以这里为准，动作栏只提示要动手的操作。
 *
 * <p>启动、停放制动、制动试验这类一次性步骤只在挡着牵引时由动作栏提示；方向在动作栏里；启动流程各开关的明细在驾驶台菜单里。 每行是“标签 + 值”，都用语言键表示，由 {@link
 * DriveSidebar} 渲染。本类不依赖服务器对象，便于单测。
 */
public final class DriveSidebarRows {

  private static final double KMH_PER_BPS = 3.6;

  /** 压缩机运转时风压后面的标记。 */
  private static final String PUMP_RUNNING = "↑";

  /** 表定时刻按服务器时区显示。 */
  private static final DateTimeFormatter CLOCK =
      DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

  /**
   * 侧边栏的一行。
   *
   * @param labelKey 标签的语言键
   * @param valueKey 值的语言键
   * @param values 值里的占位符
   */
  public record Row(String labelKey, String valueKey, Map<String, String> values) {
    public Row {
      Objects.requireNonNull(labelKey, "labelKey");
      Objects.requireNonNull(valueKey, "valueKey");
      values = values == null ? Map.of() : Map.copyOf(values);
    }
  }

  private DriveSidebarRows() {}

  /**
   * 构建侧边栏全部行。
   *
   * @param signallerWaiting 列车正停在人工控制的控制区入口等信号员排列进路：信号一行下面提示怎么呼叫信号员（车上有车掌时两短铃呼叫的是车掌，只能用命令）
   */
  public static List<Row> build(DriveSession session, long nowTick, boolean signallerWaiting) {
    return build(session, nowTick, signallerWaiting, false);
  }

  /**
   * 构建侧边栏全部行。
   *
   * @param signallerWaiting 见 {@link #build(DriveSession, long, boolean)}
   * @param inspectorProtecting 列检员在这列车上设着防护：车在车库股道上扣着，撤防护前不能发车，信号一行下面写明原因
   */
  public static List<Row> build(
      DriveSession session, long nowTick, boolean signallerWaiting, boolean inspectorProtecting) {
    return build(session, nowTick, signallerWaiting, inspectorProtecting, Optional.empty());
  }

  /** 车次已写在标题。当前许可、下一信号和距离各占一行，列检防护、越站令与呼叫提示仍紧跟当前许可。 */
  public static List<Row> build(
      DriveSession session,
      long nowTick,
      boolean signallerWaiting,
      boolean inspectorProtecting,
      Optional<DriverGuidance.Target> nextSignal) {
    Objects.requireNonNull(session, "session");
    List<Row> rows = new ArrayList<>();
    DriverLink link = session.driverLink();
    if (link != null) {
      boolean currentStop =
          session.hasFreshDirective()
              && link.directive() != null
              && (link.directive().displayAspect() == SignalAspect.STOP
                  || (session.isStopped() && link.directive().isStop()));
      cabChangeRow(session.cabChange(), session.pendingCabSeat().isPresent()).ifPresent(rows::add);
      var section = link.section();
      if (section.filter(SectionIndication::prohibitsMovement).isPresent()) {
        rows.add(
            new Row(
                "drive.sidebar.label.current-signal",
                "drive.sidebar.value.signal.cbtc-locked",
                Map.of()));
      } else {
        rows.add(
            session.isAto()
                ? new Row(
                    "drive.sidebar.label.current-signal",
                    "drive.sidebar.value.signal.ato",
                    Map.of())
                : currentStop
                    ? new Row(
                        "drive.sidebar.label.current-signal",
                        "drive.sidebar.value.signal.stop",
                        Map.of())
                    : signalRow(link, session.hasFreshDirective()));
      }
      link.skipOrder()
          .ifPresent(
              station ->
                  rows.add(
                      new Row(
                          "drive.sidebar.label.dispatch-order",
                          "drive.sidebar.value.dispatch-order.skip",
                          Map.of("station", station))));
      if (inspectorProtecting) {
        rows.add(
            new Row(
                "drive.sidebar.label.inspector",
                "drive.sidebar.value.inspector.protecting",
                Map.of()));
      }
      if (signallerWaiting) {
        rows.add(
            new Row(
                "drive.sidebar.label.signaller",
                link.guardAboard()
                    ? "drive.sidebar.value.signaller.waiting-guard"
                    : "drive.sidebar.value.signaller.waiting",
                Map.of()));
      }
      // 终点站等开出下一趟：刚跑完那一趟的下一站、表定时刻与通过站已无意义（晚点会一直往上涨），只留“下一趟”。终到停站的操作提示照常显示。
      boolean awaitingNextTrip = link.turnbackPending();
      if (section.isPresent()) {
        addSection(rows, section.get());
      } else if (!session.isAto()
          && !awaitingNextTrip
          && !currentStop
          && !inspectorProtecting
          && !signallerWaiting
          && link.directive() != null
          && !DriveHud.stationBusy(link)
          && !session.cabChange().holding()) {
        addNextSignal(rows, session.hasFreshDirective() ? nextSignal : Optional.empty());
      }
      rows.add(
          awaitingNextTrip && DriverStationHint.of(link, session.isStopped()).isEmpty()
              ? new Row(
                  "drive.sidebar.label.stop",
                  link.nextTrip().isPresent()
                      ? "drive.sidebar.value.stop.standby"
                      : "drive.sidebar.value.stop.standby-plain",
                  Map.of())
              : stationRow(link, session.isStopped()));
      if (!awaitingNextTrip) {
        link.schedule().map(DriveSidebarRows::scheduleRow).ifPresent(rows::add);
        link.nextPass().map(DriveSidebarRows::passRow).ifPresent(rows::add);
      }
      link.nextTrip().map(DriveSidebarRows::nextTripRow).ifPresent(rows::add);
      session
          .liveScore()
          .ifPresent(
              score ->
                  rows.add(
                      new Row(
                          "drive.sidebar.label.score",
                          "drive.sidebar.value.score",
                          Map.of(
                              "points",
                              String.valueOf(score.points()),
                              "grade",
                              score.grade().name()))));
    }
    rows.add(new Row("drive.sidebar.label.doors", doorsKey(session, nowTick), Map.of()));
    powerRow(session.powerSupplies(), session.setup().supply(), session.pendingPower())
        .ifPresent(rows::add);
    session.supercap().map(DriveSidebarRows::supercapRow).ifPresent(rows::add);
    CabSystems cab = session.cab();
    if (cab.enabled()) {
      rows.add(airRow(cab));
      rows.add(vigilanceRow(cab.vigilance(), nowTick, session.isStopped()));
      addFaultRows(rows, cab.faults());
    } else if (cab.faults().any() || cab.faults().doorBypassed()) {
      // standard 级的应急演练：只列出故障与门旁路。
      addFaultRows(rows, cab.faults());
    }
    // 客户端只显示前 15 行，行数紧张时先让出预告距离，避免挤掉原有的故障与门旁路提示。
    if (rows.size() > 15) {
      rows.removeIf(row -> row.labelKey().endsWith("-distance"));
      if (rows.size() > 15) {
        rows.removeIf(row -> row.labelKey().equals("drive.sidebar.label.next-signal"));
      }
    }
    return rows;
  }

  /**
   * 折返换端一行：要去第几节，计时中再加剩余秒数；坐进了驾驶座没有标记的那一端时改为请确认座位；不换端时没有这一行。
   *
   * @param confirmSeat 正在等驾驶员确认座位
   */
  static Optional<Row> cabChangeRow(CabChange change, boolean confirmSeat) {
    String label = "drive.sidebar.label.cab-change";
    if (confirmSeat) {
      return Optional.of(new Row(label, "drive.sidebar.value.cab-change.confirm", Map.of()));
    }
    return switch (change.stage()) {
      case ACTIVE -> Optional.of(
          new Row(
              label,
              "drive.sidebar.value.cab-change.active",
              Map.of(
                  "car",
                  String.valueOf(change.targetCar()),
                  "seconds",
                  String.valueOf(Math.max(0L, change.secondsLeft())))));
      case ANNOUNCED -> Optional.of(
          change.eitherEnd()
              ? new Row(label, "drive.sidebar.value.cab-change.announced-either", Map.of())
              : new Row(
                  label,
                  "drive.sidebar.value.cab-change.announced",
                  Map.of("car", String.valueOf(change.targetCar()))));
      case IDLE -> Optional.empty();
    };
  }

  /** 每个故障一行；门旁路接通时再加一行警示。 */
  private static void addFaultRows(List<Row> rows, CabFaults faults) {
    for (CabFault fault : faults.activeFaults()) {
      String suffix =
          fault == CabFault.BREAKER_TRIP
              ? "."
                  + faults
                      .breakerStage()
                      .map(stage -> stage.name().toLowerCase(Locale.ROOT))
                      .orElse("tripped")
              : "";
      rows.add(
          new Row(
              "drive.sidebar.label.fault",
              "drive.sidebar.value.fault." + fault.key() + suffix,
              Map.of()));
    }
    if (faults.doorBypassed()) {
      rows.add(
          new Row("drive.sidebar.label.door-bypass", "drive.sidebar.value.door-bypass", Map.of()));
    }
  }

  /** 共享时由正式车序和跟驰界限占用原来的两行预告。 */
  private static void addSection(List<Row> rows, SectionIndication indication) {
    String phase =
        indication.locked() ? "locked" : indication.limit().isPresent() ? "following" : "leading";
    rows.add(
        new Row(
            "drive.sidebar.label.cbtc",
            "drive.sidebar.value.cbtc." + phase,
            Map.of(
                "position",
                String.valueOf(indication.position()),
                "count",
                String.valueOf(indication.count()))));
    indication
        .limit()
        .ifPresent(
            limit ->
                rows.add(
                    new Row(
                        "drive.sidebar.label.cbtc-distance",
                        "drive.sidebar.value.signal.distance",
                        Map.of(
                            "distance",
                            DriverStationHint.formatDistance(
                                limit.capBps() <= 0 ? 0 : limit.blocks())))));
  }

  private static Row signalRow(DriverLink link, boolean fresh) {
    String label = "drive.sidebar.label.current-signal";
    DriverDirective directive = link.directive();
    if (!fresh || directive == null) {
      return new Row(label, "drive.sidebar.value.signal.none", Map.of());
    }
    DriverProtection.Decision decision = link.lastDecision();
    double permitted = decision == null ? directive.permittedBps() : decision.permittedBps();
    return new Row(
        label,
        "drive.sidebar.value.signal."
            + directive.displayAspect().name().toLowerCase(Locale.ROOT).replace('_', '-'),
        Map.of("limit_kmh", String.valueOf(Math.round(permitted * KMH_PER_BPS))));
  }

  /** 里程已由行车引导扣除。只有实际停车指令才能预告红灯，普通慢边单独标明限速。 */
  private static void addNextSignal(List<Row> rows, Optional<DriverGuidance.Target> next) {
    String label = "drive.sidebar.label.next-signal";
    if (next.isEmpty()) {
      rows.add(new Row(label, "drive.sidebar.value.signal.unknown", Map.of()));
      rows.add(
          new Row(
              "drive.sidebar.label.change-distance",
              "drive.sidebar.value.signal.no-distance",
              Map.of()));
      return;
    }
    var target = next.get();
    String indication =
        switch (target.kind()) {
          case CLEAR -> "proceed";
          case CAUTION -> "caution";
          case RISK -> "risk";
          case STOP_RISK -> "stop-risk";
          case STOP_SIGNAL -> "stop-ahead";
          case SPEED_LIMIT -> "limit";
          case STATION,
              MOVING_LIMIT,
              SECTION_LOCKED,
              CAUTION_PENDING,
              CAUTION_ACTIVE -> throw new IllegalArgumentException("非固定信号目标");
        };
    String distance =
        switch (target.kind()) {
          case CLEAR -> "next-distance";
          case STOP_SIGNAL -> "stop-distance";
          case RISK, STOP_RISK -> "risk-distance";
          case SPEED_LIMIT -> "limit-distance";
          default -> "change-distance";
        };
    rows.add(
        new Row(
            label,
            "drive.sidebar.value.signal." + indication,
            Map.of("limit_kmh", String.valueOf(Math.round(target.endSpeedBps() * KMH_PER_BPS)))));
    rows.add(
        new Row(
            "drive.sidebar.label." + distance,
            "drive.sidebar.value.signal.distance",
            Map.of("distance", DriverStationHint.formatDistance(target.distanceBlocks()))));
  }

  /** 车站一行：平时是下一站，进站时换成离停车点的距离，停妥后是停站各阶段。 */
  private static Row stationRow(DriverLink link, boolean stopped) {
    return DriverStationHint.of(link, stopped)
        .map(hint -> new Row(hint.sidebarLabelKey(), hint.sidebarKey(), hint.values()))
        .orElseGet(
            () ->
                link.targetLabel().isEmpty()
                    ? new Row(
                        "drive.sidebar.label.next-station",
                        "drive.sidebar.value.station.none",
                        Map.of())
                    : new Row(
                        "drive.sidebar.label.next-station",
                        "drive.sidebar.value.text",
                        Map.of("text", link.targetLabel())));
  }

  /** 表定时刻一行：时刻按服务器时区写，后面跟晚点或早点多少。 */
  static Row scheduleRow(DriverSchedule schedule) {
    return new Row(
        schedule.departure()
            ? "drive.sidebar.label.scheduled-departure"
            : "drive.sidebar.label.scheduled-arrival",
        "drive.sidebar.value.schedule." + schedule.state().key(),
        Map.of("time", CLOCK.format(schedule.planned()), "deviation", schedule.deviationText()));
  }

  /** 多模车的受电一行：当前用的方式，这一段要求换别的方式时后面跟要换成什么；单模车没有这一行。 */
  static Optional<Row> powerRow(
      List<org.fetarute.fetaruteTCAddon.drive.setup.PowerSupply> supplies,
      org.fetarute.fetaruteTCAddon.drive.setup.PowerSupply current,
      Optional<org.fetarute.fetaruteTCAddon.drive.setup.PowerSupply> pending) {
    if (supplies == null || supplies.size() <= 1 || current == null) {
      return Optional.empty();
    }
    return Optional.of(
        pending.isPresent()
            ? new Row(
                "drive.sidebar.label.power",
                "drive.sidebar.value.power.pending",
                Map.of("mode", current.key(), "target", pending.get().key()))
            : new Row(
                "drive.sidebar.label.power",
                "drive.sidebar.value.power.current",
                Map.of("mode", current.key())));
  }

  /** 超级电容：电量百分比；充电中、偏低、耗尽另有颜色。 */
  static Row supercapRow(SuperCapacitor supercap) {
    String state =
        supercap.charging()
            ? "charging"
            : switch (supercap.level()) {
              case NORMAL -> "normal";
              case LOW -> "low";
              case DEPLETED -> "depleted";
            };
    return new Row(
        "drive.sidebar.label.supercap",
        "drive.sidebar.value.supercap." + state,
        Map.of("percent", String.valueOf((int) Math.round(supercap.fraction() * 100.0))));
  }

  /** 下一通过站一行：站名、表定通过时刻，后面跟晚点或早点多少。 */
  static Row passRow(DriverPass pass) {
    return new Row(
        "drive.sidebar.label.next-pass",
        "drive.sidebar.value.pass." + pass.state().key(),
        Map.of(
            "station",
            pass.station(),
            "time",
            CLOCK.format(pass.planned()),
            "deviation",
            pass.deviationText()));
  }

  /** 接续的下一趟一行：开往哪里、几点发车；查不到终点站时只写车次。 */
  static Row nextTripRow(DriverNextTrip trip) {
    return new Row(
        "drive.sidebar.label.next-trip",
        trip.destination().isEmpty()
            ? "drive.sidebar.value.next-trip-code"
            : "drive.sidebar.value.next-trip",
        Map.of(
            "trip",
            trip.tripCode(),
            "destination",
            trip.destination(),
            "time",
            CLOCK.format(trip.departure())));
  }

  private static String doorsKey(DriveSession session, long nowTick) {
    DriverLink crew = session.driverLink();
    if (crew != null && crew.guardAboard()) {
      // 车门归车掌：驾驶员这边的车门状态一直是关着的，按车掌回报的写（分不出哪一侧）
      return "drive.sidebar.value.doors." + (crew.guardDoorsOpen() ? "guard-open" : "guard-closed");
    }
    boolean left = session.isLeftDoorOpen();
    boolean right = session.isRightDoorOpen();
    String state =
        left && right
            ? "both"
            : left
                ? "left"
                : right ? "right" : session.doorsClosing(nowTick) ? "closing" : "closed";
    return "drive.sidebar.value.doors." + state;
  }

  /** 风压一行：动车组为主风缸 / 制动缸，机车为主风缸 / 制动管 / 制动缸；主风缸按启动压力与封锁线着色，压缩机运转时加标记，电制动出力时换用带“再生”标记的写法。 */
  private static Row airRow(CabSystems cab) {
    AirSystem air = cab.air();
    CabConfig config = cab.config();
    double mr = air.mainReservoirKpa();
    String band =
        mr < config.tractionLockoutKpa() ? "low" : mr < config.compressorCutInKpa() ? "warn" : "ok";
    String pump = air.compressorRunning() ? PUMP_RUNNING : "";
    String mrText = String.valueOf(Math.round(mr));
    String bcText = String.valueOf(Math.round(air.brakeCylinderKpa()));
    String regen = cab.regenerating() ? "-regen" : "";
    Optional<BrakePipe> pipe = cab.brakePipe();
    if (pipe.isPresent()) {
      return new Row(
          "drive.sidebar.label.air",
          "drive.sidebar.value.air-loco" + regen + "." + band,
          Map.of(
              "mr",
              mrText,
              "bp",
              String.valueOf(Math.round(pipe.get().pressureKpa())),
              "bc",
              bcText,
              "pump",
              pump));
    }
    return new Row(
        "drive.sidebar.label.air",
        "drive.sidebar.value.air" + regen + "." + band,
        Map.of("mr", mrText, "bc", bcText, "pump", pump));
  }

  private static Row vigilanceRow(Vigilance vigilance, long nowTick, boolean stopped) {
    String label = "drive.sidebar.label.vigilance";
    if (vigilance.tripped()) {
      return new Row(label, "drive.sidebar.value.vigilance.tripped", Map.of());
    }
    if (vigilance.warning(nowTick)) {
      return new Row(
          label,
          "drive.sidebar.value.vigilance.warning",
          Map.of("seconds", String.valueOf(vigilance.warningRemainingSeconds(nowTick))));
    }
    if (stopped) {
      return new Row(label, "drive.sidebar.value.vigilance.stopped", Map.of());
    }
    return new Row(
        label,
        "drive.sidebar.value.vigilance.counting",
        Map.of("seconds", String.valueOf(vigilance.secondsUntilWarning(nowTick))));
  }
}
