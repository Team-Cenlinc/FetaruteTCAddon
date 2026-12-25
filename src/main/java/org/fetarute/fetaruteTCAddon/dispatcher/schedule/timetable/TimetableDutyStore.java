package org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable;

import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;

/**
 * 随真实列车保存的交路恢复标记；实现方只枚举仍有实体或离线编组的列车。
 *
 * <p>不另建车辆数据库：TrainCarts 保存列车时一并保存标记，销毁列车时标记随属性消失。
 * 车辆归属在启动授权恢复阶段读取，现场占用恢复完成后才能出票；读取失败应阻止补车，而不能把未知车辆当作不存在。
 */
public interface TimetableDutyStore {
  /** 只认插件实际写出的完整编码。容错解析能读出的非标准值不足以证明旧车归属。 */
  static boolean isRecordedDuty(String value) {
    return DutyRecoveryToken.parse(value)
        .filter(token -> token.tableVersion() > 0)
        .map(DutyRecoveryToken::encode)
        .filter(encoded -> encoded.equals(value))
        .isPresent();
  }

  /** 仍存在的列车名与恢复标记；无标记的车辆不在结果中。 */
  Map<String, String> read();

  /** 核对归属时也要保留暂缺标签的实体与离线编组。只保存标记的实现可直接复用读取结果。 */
  default void forEachExisting(BiConsumer<String, Optional<String>> visitor) {
    read().forEach((name, token) -> visitor.accept(name, Optional.ofNullable(token)));
  }

  /** 保存最新交路进度；empty 表示解绑、退役或不再按表运行，应删除旧标记。 */
  void write(String trainName, Optional<String> token);
}
