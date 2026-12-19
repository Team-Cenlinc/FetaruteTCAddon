package org.fetarute.fetaruteTCAddon.dispatcher.graph.repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.PendingRebuildCell;

/** 待重建方块仓库：TCC 改轨与有交路在用的节点牌子变化处，重启后照样只封锁这些地方。 */
public interface RailPendingRebuildCellRepository {

  List<PendingRebuildCell> listByWorld(UUID worldId);

  /** 整体替换一个世界的待重建方块；传空集合即清空。 */
  void replaceWorld(UUID worldId, Collection<PendingRebuildCell> cells);

  void deleteWorld(UUID worldId);
}
