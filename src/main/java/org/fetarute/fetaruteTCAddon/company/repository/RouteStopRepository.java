package org.fetarute.fetaruteTCAddon.company.repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;

/** RouteStop 仓库接口。 */
public interface RouteStopRepository {

  /** 批量核对跨公司直通交路，包含一次性交路的停靠表。 */
  List<RouteStop> listAll();

  List<RouteStop> listByRoute(UUID routeId);

  RouteStop save(RouteStop stop);

  /** 按交路与序号批量更新已有停靠点的节点和动作，不重新插入已删除的记录。 */
  void updateReferences(Collection<RouteStop> stops);

  void delete(UUID routeId, int sequence);

  void deleteAll(UUID routeId);
}
