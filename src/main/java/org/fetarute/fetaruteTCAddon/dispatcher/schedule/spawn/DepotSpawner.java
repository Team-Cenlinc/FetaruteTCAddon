package org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeTrainHandle;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainCartsRuntimeHandle;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/** 负责执行“从 Depot 生成列车”的实现，可被单测替换。 */
public interface DepotSpawner {

  /**
   * 已经生成的物理编组及其延后初始化动作。
   *
   * <p>调用方必须先取得 {@link #train()} 并建立针对精确物理 identity 的回滚边界，再调用 {@link
   * #initialize()}。初始化异常不能让已存在的物理编组逃离发车事务。
   */
  @SuppressFBWarnings(
      value = {"EI_EXPOSE_REP", "EI_EXPOSE_REP2"},
      justification = "RuntimeTrainHandle 是精确物理编组的可变控制句柄；发车事务必须保留同一实例，" + "以保证初始化、信号刷新和失败回滚操作同一列车。")
  record MaterializedSpawn(RuntimeTrainHandle train, Runnable initializer) {
    public MaterializedSpawn {
      Objects.requireNonNull(train, "train");
      initializer = initializer == null ? () -> {} : initializer;
    }

    /** 把 TrainCarts 实体适配为调度层可测试的运行时句柄。 */
    public MaterializedSpawn(MinecartGroup group, Runnable initializer) {
      this(new TrainCartsRuntimeHandle(Objects.requireNonNull(group, "group")), initializer);
    }

    /** 在调用方已经接管物理编组后执行所有可失败的标签与 warm-up 初始化。 */
    public void initialize() {
      initializer.run();
    }
  }

  /** 区块尚未就绪时，只有仍在进行的请求可以无损延后。 */
  enum ChunkStatus {
    READY,
    LOADING,
    FAILED
  }

  /**
   * 异步准备车库锚点。预测只预热区块，不认领股道、不消费正式出库要处理的失败。
   *
   * @param forecast 是否为到点前的推测请求，正式出库必须以最终选定的股道重新检查
   */
  default ChunkStatus preloadDepotChunks(NodeId depot, boolean forecast) {
    return ChunkStatus.READY;
  }

  /**
   * 尝试从指定 depot 生成列车。
   *
   * <p>实现必须在物理实体生成后立即返回；所有可能失败的后置初始化都封装到返回值，由调用方在 group-aware 事务中执行。
   *
   * @return 成功则返回物理编组与延后初始化动作
   */
  Optional<MaterializedSpawn> spawn(
      StorageProvider provider, SpawnTicket ticket, String trainName, Instant now);

  /**
   * 交路中途的区间生成点（叫车）。
   *
   * @param index 生成点在交路节点表里的下标
   * @param node 生成点（实体或自动区间点）
   * @param worldId 核验本次授权所用的世界
   * @param virtualApproach 自动点车身所在的已核验入边，实体牌沿用原来的生成方式
   * @param towardX 下一个节点相对生成点的水平方向 X 分量
   * @param towardZ 下一个节点相对生成点的水平方向 Z 分量
   */
  record EntrySpawn(
      int index,
      NodeId node,
      UUID worldId,
      Optional<RailEdge> virtualApproach,
      double towardX,
      double towardZ) {
    public EntrySpawn {
      Objects.requireNonNull(node, "node");
      Objects.requireNonNull(worldId, "worldId");
      Objects.requireNonNull(virtualApproach, "virtualApproach");
    }
  }

  /**
   * 在交路中途的区间点生成列车：车头停在区间点、车身在它后方，面朝下一个节点；交路进度从 {@code entry.index()} 起算。
   *
   * <p>与 {@link #spawn} 同一事务约定：物理编组一生成就返回，可失败的初始化封装在返回值里。默认不支持。
   *
   * @return 成功则返回物理编组与延后初始化动作
   */
  default Optional<MaterializedSpawn> spawnAtEntry(
      StorageProvider provider,
      SpawnTicket ticket,
      String trainName,
      EntrySpawn entry,
      Instant now) {
    return Optional.empty();
  }
}
