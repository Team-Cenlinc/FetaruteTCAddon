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

  /** 按世界、方块和原因解除已核对的封锁。任一行不存在时回滚。 */
  void remove(UUID worldId, Collection<PendingRebuildCell> cells);

  /** 撤回未发布的局部写入。已有的新封锁保留其首次出现时间。 */
  void restoreMissing(UUID worldId, Collection<PendingRebuildCell> cells);

  void deleteWorld(UUID worldId);
}
