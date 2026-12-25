package org.fetarute.fetaruteTCAddon.passport;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.fetarute.fetaruteTCAddon.drive.crew.SignallerScore;
import org.fetarute.fetaruteTCAddon.drive.driver.record.DriveTaskRecord;
import org.fetarute.fetaruteTCAddon.drive.driver.task.DriverTask;

/**
 * 职业累计成绩。司机与车掌按完成的任务计数；信号员按人工进路实际接入的列车计数， 站长按亲手发出的信号计数，列检员按完整检车并手动撤防的列数计数。班次终态是下岗原因，不能用驾驶任务的
 * COMPLETED 筛选。
 */
public record CareerProgress(
    long driverTrips,
    long driverS,
    long guardTrips,
    long guardS,
    long signallerTrains,
    long preRouted,
    long stationSignals,
    long departureWatches,
    long inspectedTrains,
    long inspectorQuizRight) {
  /** 职业成就允许的最大岗位数，与护照目录共用。 */
  public static final int ROLE_COUNT = 5;

  public static final CareerProgress EMPTY = new CareerProgress(0, 0, 0, 0, 0, 0, 0, 0, 0, 0);

  /** 至少有一次有效作业的岗位数。副指标与考试执照本身不增加岗位数。 */
  public int roles() {
    return (driverTrips > 0 ? 1 : 0)
        + (guardTrips > 0 ? 1 : 0)
        + (signallerTrains > 0 ? 1 : 0)
        + (stationSignals > 0 ? 1 : 0)
        + (inspectedTrains > 0 ? 1 : 0);
  }

  /** 并入一条尚未结算的记录。明细沿用各岗位记录编码器的字段， 未知岗位不计入驾驶。损坏的明细由仓库逐条隔离。 */
  public CareerProgress include(String mode, String state, String grade, String detail) {
    boolean complete = DriverTask.State.COMPLETED.name().equals(state);
    int top = "S".equals(grade) ? 1 : 0;
    return switch (mode) {
      case "MANUAL", "ATO" -> complete
          ? new CareerProgress(
              driverTrips + 1,
              driverS + top,
              guardTrips,
              guardS,
              signallerTrains,
              preRouted,
              stationSignals,
              departureWatches,
              inspectedTrains,
              inspectorQuizRight)
          : this;
      case DriveTaskRecord.MODE_GUARD -> complete
          ? new CareerProgress(
              driverTrips,
              driverS,
              guardTrips + 1,
              guardS + top,
              signallerTrains,
              preRouted,
              stationSignals,
              departureWatches,
              inspectedTrains,
              inspectorQuizRight)
          : this;
      case DriveTaskRecord.MODE_SIGNALLER -> {
        JsonObject data = JsonParser.parseString(detail).getAsJsonObject();
        long manual =
            SignallerScore.rewardedTrains(
                count(data, "trainsHandled"), count(data, "autoRouted"), count(data, "autoPassed"));
        yield new CareerProgress(
            driverTrips,
            driverS,
            guardTrips,
            guardS,
            signallerTrains + manual,
            preRouted + Math.min(manual, count(data, "preRouted")),
            stationSignals,
            departureWatches,
            inspectedTrains,
            inspectorQuizRight);
      }
      case DriveTaskRecord.MODE_STATION_MASTER -> {
        JsonObject data = JsonParser.parseString(detail).getAsJsonObject();
        yield new CareerProgress(
            driverTrips,
            driverS,
            guardTrips,
            guardS,
            signallerTrains,
            preRouted,
            stationSignals + count(data, "signals"),
            departureWatches + count(data, "departureOk"),
            inspectedTrains,
            inspectorQuizRight);
      }
      case DriveTaskRecord.MODE_INSPECTOR -> {
        JsonObject data = JsonParser.parseString(detail).getAsJsonObject();
        yield new CareerProgress(
            driverTrips,
            driverS,
            guardTrips,
            guardS,
            signallerTrains,
            preRouted,
            stationSignals,
            departureWatches,
            inspectedTrains + count(data, "trains"),
            inspectorQuizRight + count(data, "quizRight"));
      }
      default -> this;
    };
  }

  /** 早期明细没有后续新增的计数，缺项不补分。 */
  private static int count(JsonObject data, String key) {
    return data.has(key) ? Math.max(0, Integer.parseInt(data.get(key).getAsString())) : 0;
  }
}
