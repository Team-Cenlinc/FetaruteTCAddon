package org.fetarute.fetaruteTCAddon.signaller;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SectionIndication;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SignallerPlatformDesk;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SignallerTrainDesk;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.Timetable;
import org.fetarute.fetaruteTCAddon.display.pids.yard.YardArea;

/** 信号员模块看到的外部世界：控制区目录、调度图、占用、列车进度与玩家位置。只读（除了 {@link #reevaluate} 与改停股道），只在主线程调用； 测试用假的实现。 */
interface SignallerWorld {

  /** 控制区：名称与成员；找不到时为空。 */
  Optional<Zone> zone(String operator, String zone);

  /** 各世界当前的调度图快照。 */
  Map<UUID, RailGraph> graphs();

  /** 一个世界当前的调度图快照（闸每次都要问，不复制整张表）。 */
  default Optional<RailGraph> graph(UUID worldId) {
    return Optional.ofNullable(graphs().get(worldId));
  }

  /** 信号楼只读已经生效的区间监督，不发起查险或授权。 */
  default Optional<SectionIndication> section(String train) {
    return Optional.empty();
  }

  /** 查询这条实际持有能否和本车已经获得的行车权限共存。 */
  default boolean sharedClaim(String train, OccupancyClaim other) {
    return false;
  }

  /** 全部占用。 */
  List<OccupancyClaim> claims();

  /** 全部列车的交路进度（列车名 → 进度）。 */
  Map<String, RouteProgressRegistry.RouteProgressEntry> progress();

  /** 交路定义。 */
  Optional<RouteDefinition> route(UUID routeUuid);

  /** 列车正在停站（停站计时中或挂着发车门控）。 */
  boolean dwelling(String trainName);

  /** 列车表与车次窗用的信息。 */
  TrainInfo info(String trainName);

  /** 立刻重评这列车的信号与出站门控（发许可、放行扣车之后）。 */
  void reevaluate(String trainName);

  /** 改停股道。 */
  SignallerPlatformDesk platforms();

  /** 取消车次。 */
  SignallerTrainDesk trains();

  /** 在线玩家此刻的位置与状态；不在线时为空。 */
  Optional<PlayerSpot> player(UUID player);

  /** 这个运营商名下的全部控制区（认出嵌在大区里、管理员划好的小区用）。 */
  default List<Zone> zones(String operator) {
    return List.of();
  }

  /** 车上有真人驾驶员或车掌：值守中的模拟事件不借这样的车出题，免得真人收到莫名其妙的对话。 */
  default boolean crewed(String trainName) {
    return false;
  }

  /** 已发布的时刻表（中心工位估工作量用，见 {@link ZoneWorkload}）；时刻表功能没开时为空。 */
  default List<Timetable> timetables() {
    return List.of();
  }

  /** 车站的站名；查不到时为空。 */
  default Optional<String> stationName(String operator, String code) {
    return Optional.empty();
  }

  /** 调度图节点所在车站的站名；不是车站节点或查不到时为空。 */
  default Optional<String> stationNameOfNode(String nodeId) {
    return Optional.empty();
  }

  /**
   * 控制区。
   *
   * @param operator 运营商代码（大写）
   * @param code 控制区代码
   * @param name 名称
   * @param members 成员车站与车库
   */
  record Zone(String operator, String code, String name, List<YardArea.Member> members) {
    public Zone {
      Objects.requireNonNull(operator, "operator");
      Objects.requireNonNull(code, "code");
      Objects.requireNonNull(name, "name");
      members = List.copyOf(members);
    }
  }

  /**
   * @param label 控制台上的车次：自动生成的列车名取末尾 4 位序号，别的名字取车次号，都没有时为列车名
   * @param lineColor 线路色
   * @param delaySeconds 晚点秒数（早到为负）；不按表运行时为空
   */
  record TrainInfo(
      String label,
      Optional<Integer> lineColor,
      OptionalLong delaySeconds,
      Optional<String> delayStamp) {
    public TrainInfo {
      Objects.requireNonNull(label, "label");
      lineColor = lineColor == null ? Optional.empty() : lineColor;
      delaySeconds = delaySeconds == null ? OptionalLong.empty() : delaySeconds;
      delayStamp = delayStamp == null ? Optional.empty() : delayStamp;
    }
  }

  /**
   * 玩家的位置与状态。
   *
   * @param name 玩家名
   * @param world 所在世界
   * @param x x
   * @param y y
   * @param z z
   * @param fit 活着（死亡算不在岗；换游戏模式由事件另行处理）
   */
  record PlayerSpot(String name, UUID world, double x, double y, double z, boolean fit) {}

  /** 绑着这片控制区、设为中心工位的控制台（指空工位用）。 */
  default List<Seat> workstations(String operator, String zone) {
    return List.of();
  }

  /**
   * 一块中心工位控制台。
   *
   * @param screen 屏幕
   * @param world 所在世界
   * @param x 屏幕锚点方块的位置
   * @param y y
   * @param z z
   */
  record Seat(UUID screen, UUID world, int x, int y, int z) {}
}
