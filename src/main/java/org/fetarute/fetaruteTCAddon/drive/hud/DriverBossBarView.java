package org.fetarute.fetaruteTCAddon.drive.hud;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import org.fetarute.fetaruteTCAddon.drive.driver.CabChange;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverGuidance;

/**
 * 驾驶员 Boss 栏这一帧显示什么：标题的语言键与占位符、建议速度、是否提示开始制动、颜色与进度。
 *
 * <p>折返换端时显示要去第几节驾驶室与剩余时间；停站中（开门到发车）显示停站阶段，进度是剩余停站时间；其余时候显示行车引导的目标， 进度是离目标的距离占引导范围的比例。 本类不依赖服务器对象，由
 * {@link DriveBossBar} 渲染。
 *
 * @param titleKey 标题主体的语言键
 * @param values 标题里的占位符
 * @param suggestedKmh 建议速度（km/h）；不显示时为空
 * @param brake 提示开始制动
 * @param ato 在 ATO 运行
 * @param tone 颜色
 * @param progress 进度，0–1
 */
public record DriverBossBarView(
    String titleKey,
    Map<String, String> values,
    OptionalInt suggestedKmh,
    boolean brake,
    boolean ato,
    Tone tone,
    double progress) {

  /** Boss 栏的颜色，按目标种类区分。 */
  public enum Tone {
    /** 前方畅通、发车信号。 */
    GREEN,
    /** 前方限速降低、关门。 */
    YELLOW,
    /** 进站、开门。 */
    BLUE,
    /** 停车信号、开始制动。 */
    RED,
    /** 停站计时、等待发车、无行车许可。 */
    WHITE
  }

  private static final double KMH_PER_BPS = 3.6;

  /** 停车信号离车头不到这么远（格）就写“就地停车”，不写距离。 */
  private static final double STOP_HERE_BLOCKS = 0.5;

  /** 停稳时建议速度低于它（格/秒）就不显示（停在停车点前显示“建议 0”没有意义）。 */
  private static final double SHOW_SUGGESTION_BPS = 0.3;

  public DriverBossBarView {
    Objects.requireNonNull(titleKey, "titleKey");
    values = values == null ? Map.of() : Map.copyOf(values);
    suggestedKmh = suggestedKmh == null ? OptionalInt.empty() : suggestedKmh;
    Objects.requireNonNull(tone, "tone");
    progress = Double.isFinite(progress) ? Math.max(0.0, Math.min(1.0, progress)) : 1.0;
  }

  /**
   * 组装这一帧。
   *
   * @param stationHint 车站提示（{@link DriverStationHint#of}）
   * @param advice 行车引导
   * @param dwellTotalTicks 本次停站的总时长（用于停站进度）；不知道时为空
   * @param dwellRemainingTicks 剩余停站时长
   * @param ato 在 ATO 运行
   * @param hasDirective 已收到调度的行车许可（ATO 下忽略）
   * @param stopped 是否停稳
   * @param stationLabel 前方停车点的站名
   * @param rangeBlocks 引导范围（格）
   */
  public static DriverBossBarView of(
      Optional<DriverStationHint.Hint> stationHint,
      DriverGuidance.Advice advice,
      OptionalLong dwellTotalTicks,
      long dwellRemainingTicks,
      boolean ato,
      boolean hasDirective,
      boolean stopped,
      String stationLabel,
      double rangeBlocks) {
    Objects.requireNonNull(advice, "advice");
    if (advice.target().kind() != DriverGuidance.TargetKind.SECTION_LOCKED
        && stationHint.isPresent()
        && stationHint.get().atStation()) {
      return atStation(stationHint.get(), dwellTotalTicks, dwellRemainingTicks, ato);
    }
    if (!ato
        && !hasDirective
        && advice.target().kind() != DriverGuidance.TargetKind.SECTION_LOCKED) {
      return new DriverBossBarView(
          "drive.bossbar.no-signal", Map.of(), OptionalInt.empty(), false, false, Tone.WHITE, 1.0);
    }
    if (stopped
        && (advice.target().kind() == DriverGuidance.TargetKind.STOP_SIGNAL
            || (advice.target().kind() == DriverGuidance.TargetKind.MOVING_LIMIT
                && advice.suggestedBps() <= 0))) {
      return new DriverBossBarView(
          advice.target().kind() == DriverGuidance.TargetKind.MOVING_LIMIT
              ? "drive.bossbar.cbtc-wait"
              : "drive.bossbar.stop-hold",
          Map.of(),
          OptionalInt.empty(),
          false,
          ato,
          Tone.RED,
          0);
    }
    OptionalInt suggestion =
        ato || (stopped && advice.suggestedBps() < SHOW_SUGGESTION_BPS)
            ? OptionalInt.empty()
            : OptionalInt.of((int) Math.round(advice.suggestedBps() * KMH_PER_BPS));
    DriverGuidance.Target target = advice.target();
    double progress = advice.progress(rangeBlocks);
    String distance =
        Double.isFinite(target.distanceBlocks())
            ? DriverStationHint.formatDistance(target.distanceBlocks())
            : "";
    if (!ato && target.kind() == DriverGuidance.TargetKind.CLEAR) {
      if (advice.nextSignal().isEmpty()) {
        return new DriverBossBarView(
            "drive.bossbar.unconfirmed",
            Map.of(),
            OptionalInt.empty(),
            false,
            false,
            Tone.WHITE,
            0.0);
      }
      if (advice.nextSignal().get().kind() != DriverGuidance.TargetKind.CLEAR) {
        // 限制在引导范围以外时只报本段许可，避免同时报“前方畅通”。
        return new DriverBossBarView(
            "drive.bossbar.current-limit",
            Map.of("limit_kmh", String.valueOf(Math.round(target.endSpeedBps() * KMH_PER_BPS))),
            suggestion,
            false,
            false,
            Tone.WHITE,
            1.0);
      }
    }
    return switch (target.kind()) {
      case CAUTION_PENDING, CAUTION_ACTIVE -> new DriverBossBarView(
          target.kind() == DriverGuidance.TargetKind.CAUTION_PENDING
              ? "drive.bossbar.caution-pending"
              : "drive.bossbar.current-limit",
          Map.of("limit_kmh", String.valueOf(Math.round(target.endSpeedBps() * KMH_PER_BPS))),
          OptionalInt.empty(),
          false,
          false,
          Tone.YELLOW,
          0);
      case SECTION_LOCKED -> new DriverBossBarView(
          "drive.bossbar.cbtc-locked", Map.of(), OptionalInt.empty(), false, ato, Tone.RED, 0);
      case MOVING_LIMIT -> new DriverBossBarView(
          switch (advice.action()) {
            case COAST -> "drive.bossbar.cbtc-coast";
            case PREPARE -> "drive.bossbar.cbtc-prepare";
            default -> "drive.bossbar.cbtc-limit";
          },
          Map.of("distance", distance),
          suggestion,
          advice.brake(),
          ato,
          target.distanceBlocks() < STOP_HERE_BLOCKS
              ? Tone.RED
              : advice.prepare() || advice.brake() ? Tone.YELLOW : Tone.BLUE,
          progress);
      case STOP_RISK -> new DriverBossBarView(
          advice.action() == DriverGuidance.Action.COAST
              ? "drive.bossbar.stop-risk-coast"
              : "drive.bossbar.stop-risk",
          Map.of("distance", distance),
          suggestion,
          advice.brake(),
          ato,
          Tone.YELLOW,
          progress);
      case STOP_SIGNAL -> new DriverBossBarView(
          target.distanceBlocks() < STOP_HERE_BLOCKS
              ? "drive.bossbar.stop-signal-here"
              : advice.prepare() ? "drive.bossbar.prepare-stop" : "drive.bossbar.stop-signal",
          Map.of("distance", distance),
          suggestion,
          advice.brake(),
          ato,
          Tone.RED,
          progress);
      case STATION -> new DriverBossBarView(
          advice.prepare() ? "drive.bossbar.prepare-station" : "drive.bossbar.station-approach",
          Map.of("station", stationLabel == null ? "" : stationLabel, "distance", distance),
          suggestion,
          advice.brake(),
          ato,
          Tone.BLUE,
          progress);
      case SPEED_LIMIT, CAUTION, RISK -> new DriverBossBarView(
          switch (advice.action()) {
            case HOLD -> "drive.bossbar.hold-limit";
            case COAST -> "drive.bossbar.coast-limit";
            case PREPARE -> target.kind() == DriverGuidance.TargetKind.RISK
                ? "drive.bossbar.risk"
                : "drive.bossbar.prepare-limit";
            default -> switch (target.kind()) {
              case CAUTION -> "drive.bossbar.caution";
              case RISK -> "drive.bossbar.risk";
              default -> "drive.bossbar.limit";
            };
          },
          Map.of(
              "limit_kmh",
              String.valueOf(Math.round(target.endSpeedBps() * KMH_PER_BPS)),
              "distance",
              distance),
          suggestion,
          advice.brake(),
          ato,
          Tone.YELLOW,
          progress);
      case CLEAR -> ato
          ? new DriverBossBarView(
              "drive.bossbar.ato-clear",
              Map.of("station", stationLabel == null ? "" : stationLabel),
              OptionalInt.empty(),
              false,
              true,
              Tone.GREEN,
              1.0)
          : new DriverBossBarView(
              "drive.bossbar.clear",
              Map.of("limit_kmh", String.valueOf(Math.round(target.endSpeedBps() * KMH_PER_BPS))),
              suggestion,
              false,
              false,
              Tone.GREEN,
              1.0);
    };
  }

  /**
   * 折返换端中：放行前提前告知时写下一趟由第几节开出；放行后计时时写去第几节、还剩几秒，进度是剩余时间。
   *
   * @return 不在换端时为空
   */
  public static Optional<DriverBossBarView> cabChange(
      CabChange.Stage stage, int targetCar, long secondsLeft, long reserveSeconds) {
    return switch (stage) {
      case ANNOUNCED -> Optional.of(
          new DriverBossBarView(
              targetCar > 0
                  ? "drive.bossbar.cab-change.announced"
                  : "drive.bossbar.cab-change.announced-either",
              targetCar > 0 ? Map.of("car", String.valueOf(targetCar)) : Map.of(),
              OptionalInt.empty(),
              false,
              false,
              Tone.YELLOW,
              1.0));
      case ACTIVE -> Optional.of(
          new DriverBossBarView(
              "drive.bossbar.cab-change.active",
              Map.of(
                  "car",
                  String.valueOf(targetCar),
                  "seconds",
                  String.valueOf(Math.max(0L, secondsLeft))),
              OptionalInt.empty(),
              false,
              false,
              Tone.YELLOW,
              reserveSeconds > 0L ? Math.max(0L, secondsLeft) / (double) reserveSeconds : 1.0));
      case IDLE -> Optional.empty();
    };
  }

  /** 停站中：开门、停站计时、关门、等待发车、发车信号。 */
  private static DriverBossBarView atStation(
      DriverStationHint.Hint hint,
      OptionalLong dwellTotalTicks,
      long dwellRemainingTicks,
      boolean ato) {
    String key = "drive.bossbar.station." + hint.key().substring("drive.hud.station.".length());
    return switch (hint.kind()) {
      case DWELL -> new DriverBossBarView(
          key,
          hint.values(),
          OptionalInt.empty(),
          false,
          ato,
          Tone.WHITE,
          dwellTotalTicks.isPresent() && dwellTotalTicks.getAsLong() > 0L
              ? dwellRemainingTicks / (double) dwellTotalTicks.getAsLong()
              : 1.0);
      case DEPART -> new DriverBossBarView(
          key, hint.values(), OptionalInt.empty(), false, ato, Tone.GREEN, 1.0);
      case OPEN_DOORS -> new DriverBossBarView(
          key, hint.values(), OptionalInt.empty(), false, ato, Tone.BLUE, 1.0);
      case CLOSE_DOORS, DOORS_CLOSING -> new DriverBossBarView(
          key, hint.values(), OptionalInt.empty(), false, ato, Tone.YELLOW, 1.0);
      default -> new DriverBossBarView(
          key, hint.values(), OptionalInt.empty(), false, ato, Tone.WHITE, 1.0);
    };
  }
}
