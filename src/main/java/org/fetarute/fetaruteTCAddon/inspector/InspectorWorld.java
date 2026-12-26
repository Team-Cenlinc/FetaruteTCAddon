package org.fetarute.fetaruteTCAddon.inspector;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/** 列检模块看到的外部世界：在线玩家、调度图上的车库股道、提前出车与列车。测试用假实现替换。只在主线程调用。 */
interface InspectorWorld {

  /** 世界里的一个位置。 */
  record Spot(String world, double x, double y, double z) {

    /** 与另一点的距离；不在同一世界时为无穷大。 */
    double distance(Spot other) {
      if (other == null || !world.equals(other.world)) {
        return Double.POSITIVE_INFINITY;
      }
      double dx = x - other.x;
      double dy = y - other.y;
      double dz = z - other.z;
      return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
  }

  /**
   * 玩家此刻的样子。
   *
   * @param name 玩家名
   * @param feet 脚下位置
   * @param eye 眼睛位置
   * @param lookX 视线方向（单位向量）
   * @param lookY 视线方向
   * @param lookZ 视线方向
   * @param alive 活着
   */
  record PlayerSpot(
      String name, Spot feet, Spot eye, double lookX, double lookY, double lookZ, boolean alive) {}

  /**
   * 车库的一条股道（调度图上的车库节点）。
   *
   * @param node 节点写法（{@code 运营商:D:车库:股道}）
   * @param number 股道号
   * @param spot 车库牌子的位置
   */
  record Track(String node, int number, Spot spot) {}

  /**
   * 一节车厢。
   *
   * @param center 车厢中心
   * @param frontWheel 前转向架
   * @param rearWheel 后转向架
   */
  record Car(Spot center, Spot frontWheel, Spot rearWheel) {}

  /**
   * 一列车。
   *
   * @param label 给人看的车次
   * @param head 车头最前端
   * @param forwardX 车头朝向（水平单位向量）
   * @param forwardZ 车头朝向
   * @param cars 车厢，从车头到车尾
   */
  record Train(String label, Spot head, double forwardX, double forwardZ, List<Car> cars) {
    public Train {
      cars = cars == null ? List.of() : List.copyOf(cars);
    }
  }

  /** 提前出车的结果。 */
  enum EarlyOutcome {
    /** 已出票。 */
    ISSUED,
    /** 下一班还没到可以提前的时候。 */
    TOO_EARLY,
    /** 下一班已经出票或已有车在跑。 */
    ALREADY_OUT,
    /** 其他原因出不了：没有时刻表、没有班次、股道占着。 */
    UNAVAILABLE
  }

  /**
   * 提前出车的结果。
   *
   * @param outcome 结果
   * @param ticket 出的票（仅 {@link EarlyOutcome#ISSUED}）
   * @param tripCode 车次（仅 {@link EarlyOutcome#ISSUED}）
   * @param departure 计划出库时刻（仅 {@link EarlyOutcome#ISSUED}）
   * @param track 出库股道（仅 {@link EarlyOutcome#ISSUED}）
   */
  record Early(
      EarlyOutcome outcome, UUID ticket, String tripCode, Instant departure, String track) {
    static Early of(EarlyOutcome outcome) {
      return new Early(outcome, null, "", null, "");
    }
  }

  Optional<PlayerSpot> player(UUID player);

  /** 调度图上的全部车库股道。 */
  List<Track> depotTracks();

  /**
   * 从这些股道开出的下一班现在就出票，车在股道上等到计划时刻。
   *
   * @param acceptsTrack 计划出库的股道算不算在这里
   * @param now 当前时刻
   * @param maxLead 最多提前多久
   */
  Early requestEarly(Predicate<String> acceptsTrack, Instant now, Duration maxLead);

  /** 回库试点只接受完整股道号。 */
  boolean returnTrack(String track);

  /** 主线程改码后替换本服白名单，避免重建岗位和打断其他运营商的列检。 */
  void replaceReturnTracks(List<String> tracks);

  /** 只读预测该股道可用至何时，缺调度数据或身份不符时不接车。 */
  Optional<Instant> returnUntil(
      String train, String track, Object identity, Instant now, Instant limit);

  /** 回库作业中核对原车身份和新出现的进路冲突。 */
  boolean returnClear(String train, String track, Object identity, Instant now);

  /** 这张票提前出的车已经出来、在车库等候时为列车名。 */
  Optional<String> heldTrain(UUID ticket);

  /** 列车此刻的样子。指定原车身份时，同名换车也视为离开。 */
  Optional<Train> train(String trainName, Optional<Object> identity);
}
