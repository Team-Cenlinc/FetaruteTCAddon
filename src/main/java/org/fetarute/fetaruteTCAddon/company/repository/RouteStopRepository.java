package org.fetarute.fetaruteTCAddon.company.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;

/** RouteStop 仓库接口。 */
public interface RouteStopRepository {

  /** 批量核对跨公司直通交路，包含一次性交路的停靠表。 */
  List<RouteStop> listAll();

  List<RouteStop> listByRoute(UUID routeId);

  RouteStop save(RouteStop stop);

  /** 在当前写事务内锁定整份停靠表，再读取交路及权限。SQLite 由单连接事务串行。 */
  List<RouteStop> listForEdit(UUID routeId);

  /** 单个已确认的停站修改，序号是持久化序号，保留旧值缺省与显式秒数的区别。 */
  record DwellReceipt(
      UUID preview,
      UUID identity,
      UUID route,
      int sequence,
      Optional<Integer> before,
      int seconds,
      String revision,
      Instant committedAt) {}

  /** 只修改现有 STOP 的停站秒数，回执与变更同一事务写入，重复预览不得重放。 */
  void applyDwell(DwellReceipt receipt);

  /** 只允许按原操作者与预览 ID 核对是否已经提交。 */
  Optional<DwellReceipt> receipt(UUID preview, UUID identity);

  /** 结构编辑回执。前后值只含用户核对过的站序、站台和停靠类型，不写入隐藏的动作行。 */
  record StopReceipt(
      UUID preview,
      UUID identity,
      UUID route,
      String before,
      String after,
      String revision,
      Instant committedAt) {}

  /** 在锁定停靠表的事务中批量替换本交路，回执重复或写入失败时一起回滚。 */
  void replaceStops(StopReceipt receipt, List<RouteStop> stops);

  /** 核对本人已提交的结构编辑。 */
  Optional<StopReceipt> stopReceipt(UUID preview, UUID identity);

  /** 按交路与序号批量更新已有停靠点的节点和动作，不重新插入已删除的记录。 */
  void updateReferences(Collection<RouteStop> stops);

  void delete(UUID routeId, int sequence);

  void deleteAll(UUID routeId);
}
