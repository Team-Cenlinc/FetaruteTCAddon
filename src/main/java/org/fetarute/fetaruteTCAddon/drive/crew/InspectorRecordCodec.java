package org.fetarute.fetaruteTCAddon.drive.crew;

import com.google.gson.JsonObject;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.drive.driver.record.DriveTaskRecord;
import org.fetarute.fetaruteTCAddon.drive.driver.score.ScoreRules;

/**
 * 列检员班次的记录（{@code drive_task_records}，mode 为 {@link DriveTaskRecord#MODE_INSPECTOR}）。
 *
 * <p>与站长记录同一写法：时刻表用全零的哨兵 UUID，运营日取下岗时刻按服务器时区的日期，车次号与列车留空，交路代码一栏记车库代码，终态一栏记下岗原因。明细带 formatVersion
 * 与班次里的各项计数。
 */
public final class InspectorRecordCodec {

  /** 明细格式版本。 */
  public static final int FORMAT_VERSION = 3;

  private InspectorRecordCodec() {}

  /**
   * 一个班次的记录。
   *
   * @param id 记录 ID
   * @param serverId 产生记录的服务器；单服时为 {@code null}
   * @param result 成绩
   * @param zone 运营日按这个时区取下岗时刻的日期（服务器时区）
   */
  public static DriveTaskRecord record(
      UUID id, String serverId, InspectorShift shift, ScoreRules.Result result, ZoneId zone) {
    LocalDate serviceDate = shift.end().atZone(zone).toLocalDate();
    return new DriveTaskRecord(
        id,
        serverId,
        shift.player(),
        shift.playerName(),
        SignallerRecordCodec.NO_TIMETABLE,
        "",
        serviceDate,
        shift.depot(),
        "",
        DriveTaskRecord.MODE_INSPECTOR,
        shift.endReason().name(),
        result.points(),
        result.grade().name(),
        shift.start(),
        shift.end(),
        encode(shift));
  }

  /** 最近班次的异常统计。旧记录缺少异常总数时只展示当时记录的列数和评级。 */
  public static Map<String, String> summary(DriveTaskRecord record) {
    Map<String, String> values = new java.util.HashMap<>();
    values.put("depot", record.routeCode());
    values.put("grade", record.grade());
    values.put("points", String.valueOf(record.points()));
    values.put("trains", "—");
    values.put("detected", "—");
    values.put("missed", "—");
    try {
      JsonObject detail =
          com.google.gson.JsonParser.parseString(record.detailJson()).getAsJsonObject();
      if (detail.has("trains")) {
        values.put("trains", detail.get("trains").getAsString());
      }
      if (detail.has("faults") && detail.get("faults").getAsInt() > 0) {
        int faults = detail.get("faults").getAsInt();
        values.put(
            "detected", Math.round(100.0 * detail.get("detected").getAsInt() / faults) + "%");
        values.put(
            "missed", Math.round(100.0 * detail.get("missedFaults").getAsInt() / faults) + "%");
      }
    } catch (RuntimeException ignored) {
      // 单条旧明细不完整时仍显示该班次的成绩。
    }
    return Map.copyOf(values);
  }

  /** 明细 JSON：车库、时长与各项计数。键只增不改。 */
  public static String encode(InspectorShift shift) {
    InspectorShift.Counts counts = shift.counts();
    JsonObject root = new JsonObject();
    root.addProperty("formatVersion", FORMAT_VERSION);
    root.addProperty("role", "inspector");
    root.addProperty("depot", shift.depot());
    root.addProperty("durationSeconds", shift.duration().toSeconds());
    root.addProperty("faults", counts.faults());
    root.addProperty("detected", counts.detected());
    root.addProperty("exam", shift.examined());
    root.addProperty("incomplete", counts.incomplete());
    root.addProperty("trains", counts.trains());
    root.addProperty("paidLocal", counts.paidLocal());
    root.addProperty("paidRepair", counts.paidRepair());
    root.addProperty("quizRight", counts.quizRight());
    root.addProperty("knocked", counts.knocked());
    root.addProperty("faultsHandled", counts.faultsHandled());
    root.addProperty("missedPoints", counts.missedPoints());
    root.addProperty("missedFaults", counts.missedFaults());
    root.addProperty("falseCalls", counts.falseCalls());
    root.addProperty("protectionTimeouts", counts.protectionTimeouts());
    root.addProperty("missedTrains", counts.missedTrains());
    root.addProperty("endReason", shift.endReason().name().toLowerCase(Locale.ROOT));
    return root.toString();
  }
}
