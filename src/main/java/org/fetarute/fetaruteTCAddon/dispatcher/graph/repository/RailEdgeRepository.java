package org.fetarute.fetaruteTCAddon.dispatcher.graph.repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeRecord;

/** RailEdge（区间）仓库接口。 */
public interface RailEdgeRepository {

  List<RailEdgeRecord> listByWorld(UUID worldId);

  void replaceWorld(UUID worldId, Collection<RailEdgeRecord> edges);

  /** 在同一事务内只删除指定世界的旧边，并按完整主键插入或更新有变化的边。 */
  void applyChanges(
      UUID worldId, Collection<EdgeId> removed, Collection<RailEdgeRecord.Encoded> upserts);

  void deleteWorld(UUID worldId);
}
