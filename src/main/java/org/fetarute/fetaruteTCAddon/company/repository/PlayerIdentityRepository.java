package org.fetarute.fetaruteTCAddon.company.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.model.PlayerIdentity;

/** 玩家身份仓库接口。 */
public interface PlayerIdentityRepository {

  Optional<PlayerIdentity> findById(UUID id);

  Optional<PlayerIdentity> findByPlayerUuid(UUID playerUuid);

  List<PlayerIdentity> listAll();

  /** 按玩家 UUID 原子建档。并发创建时返回胜出的身份，保留其主键、外部关联和元数据。 */
  PlayerIdentity createIfAbsent(PlayerIdentity candidate);

  PlayerIdentity save(PlayerIdentity identity);

  void delete(UUID id);
}
