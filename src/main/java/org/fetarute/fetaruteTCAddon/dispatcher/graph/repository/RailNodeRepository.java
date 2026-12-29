package org.fetarute.fetaruteTCAddon.dispatcher.graph.repository;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;

/** RailNode（节点牌子）仓库接口。 */
public interface RailNodeRepository {

  /** 跨世界改码时也要检查未载入世界，不能只查 Bukkit 已加载的世界。 */
  List<RailNodeRecord> listAll();

  List<RailNodeRecord> listByWorld(UUID worldId);

  /** 本仓库在该世界写入时递增，用于检测后台核对之后到换图之前的改牌。回滚也可作废旧预览。 */
  long revision(UUID worldId);

  void upsert(RailNodeRecord node);

  /** 仅迁移节点 ID、TC 目的地和运营商文本。旧节点缺失或新 ID 已占用时整批回滚。 */
  void renameNodes(Map<RailNodeRecord, RailNodeRecord> changes);

  /** 同一位置上的节点（正常至多一个）。 */
  List<RailNodeRecord> listByPosition(UUID worldId, int x, int y, int z);

  /**
   * 删除指定节点。
   *
   * @return 删掉的行数；0 表示库里本来就没有
   */
  int delete(UUID worldId, NodeId nodeId);

  void deleteByPosition(UUID worldId, int x, int y, int z);

  void replaceWorld(UUID worldId, Collection<RailNodeRecord> nodes);

  void deleteWorld(UUID worldId);
}
