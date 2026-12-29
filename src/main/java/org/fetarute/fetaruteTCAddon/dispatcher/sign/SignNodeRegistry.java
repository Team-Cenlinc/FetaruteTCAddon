package org.fetarute.fetaruteTCAddon.dispatcher.sign;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Consumer;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointKind;

/**
 * 保存牌子注册的节点定义，供调度图构建或 TC 路由同步使用。
 *
 * <p>本注册表以“世界 UUID + 方块坐标”作为唯一键，确保多世界不冲突；同时提供按 {@link NodeId} 查询用于冲突检测与诊断。
 */
public final class SignNodeRegistry {

  private final ConcurrentMap<BlockKey, SignNodeInfo> definitions = new ConcurrentHashMap<>();
  private final Consumer<String> debugLogger;
  private volatile Runnable changeListener = () -> {};
  private final java.util.concurrent.atomic.AtomicLong revision =
      new java.util.concurrent.atomic.AtomicLong();

  /** 后台核对牌子登记后，主线程凭修订号判定核对结果是否仍然可用。 */
  public long revision() {
    return revision.get();
  }

  private void changed() {
    revision.incrementAndGet();
    changeListener.run();
  }

  private Optional<BlockKey> renaming = Optional.empty();

  /** 主线程改码已经统一管理 SQL 与注册表，改牌事件里只走保护检查，避免嵌套建牌事务。 */
  public void duringRename(Block block, Runnable write) {
    if (renaming.isPresent()) {
      throw new IllegalStateException("改牌事件重入");
    }
    renaming = Optional.of(key(block));
    try {
      write.run();
    } finally {
      renaming = Optional.empty();
    }
  }

  public boolean isRenaming(Block block) {
    return renaming.isPresent() && block != null && renaming.get().equals(key(block));
  }

  public SignNodeRegistry() {
    this(message -> {});
  }

  public SignNodeRegistry(Consumer<String> debugLogger) {
    this.debugLogger = debugLogger != null ? debugLogger : message -> {};
  }

  /** 设置节点牌子增删的监听者（停车位置标的股道缓存据此作废）；可能在异步线程回调，只能做轻量操作。传 {@code null} 取消监听。 */
  public void setChangeListener(Runnable listener) {
    this.changeListener = listener == null ? () -> {} : listener;
  }

  /**
   * 写入或覆盖指定方块位置的节点定义。
   *
   * <p>注意：同一个方块位置重复建牌会覆盖旧值；而“不同方块但同 NodeId”的冲突由上层在 build 阶段阻止。
   */
  public void put(Block block, SignNodeDefinition definition) {
    Objects.requireNonNull(block, "block");
    Objects.requireNonNull(definition, "definition");
    Location location = block.getLocation();
    World world = location.getWorld();
    if (world == null) {
      throw new IllegalArgumentException("牌子所在方块缺少世界信息");
    }
    put(
        world.getUID(),
        world.getName(),
        location.getBlockX(),
        location.getBlockY(),
        location.getBlockZ(),
        definition);
    debugLogger.accept("注册节点 " + definition.nodeId().value() + " @ " + formatLocation(block));
  }

  /** 按坐标写入节点定义（用于从存储或扫描结果恢复注册表，不会触发区块加载）。 */
  public void put(
      UUID worldId, String worldName, int x, int y, int z, SignNodeDefinition definition) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(definition, "definition");
    String safeWorldName = worldName == null ? "unknown" : worldName;
    definitions.put(
        new BlockKey(worldId, x, y, z),
        new SignNodeInfo(definition, worldId, safeWorldName, x, y, z));
    changed();
  }

  private static final List<BlockFace> SIDES =
      List.of(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST);

  /** 在固定数量的坐标查询中兼顾库牌和经过牌，站库保护优先。侧挂牌还须由 TC 核对实际绑定股道。 */
  Optional<SignNodeInfo> guardSignNear(Block rail) {
    UUID world = rail.getWorld().getUID();
    SignNodeInfo waypoint = null;
    for (int offset = 2; offset >= 1; offset--) {
      var candidate =
          definitions.get(new BlockKey(world, rail.getX(), rail.getY() - offset, rail.getZ()));
      if (candidate != null
          && (candidate.definition().nodeType() == NodeType.STATION
              || candidate.definition().nodeType() == NodeType.DEPOT)) {
        return Optional.of(candidate);
      }
      if (isWaypoint(candidate)) {
        waypoint = candidate;
      }
    }
    for (var side : SIDES) {
      var candidate =
          definitions.get(
              new BlockKey(
                  world,
                  rail.getX() + side.getModX(),
                  rail.getY() - 1,
                  rail.getZ() + side.getModZ()));
      if (candidate != null && candidate.definition().nodeType() == NodeType.DEPOT) {
        return Optional.of(candidate);
      }
      if (waypoint == null && isWaypoint(candidate)) {
        waypoint = candidate;
      }
    }
    return Optional.ofNullable(waypoint);
  }

  private static boolean isWaypoint(SignNodeInfo candidate) {
    return candidate != null
        && candidate.definition().nodeType() == NodeType.WAYPOINT
        && candidate
            .definition()
            .waypointMetadata()
            .filter(w -> w.kind() == WaypointKind.INTERVAL || w.kind().isThroat())
            .isPresent();
  }

  public Optional<SignNodeDefinition> get(Block block) {
    Objects.requireNonNull(block, "block");
    return Optional.ofNullable(definitions.get(key(block))).map(SignNodeInfo::definition);
  }

  /**
   * 按 NodeId 查找已注册的信息，用于检测“同名节点”冲突。
   *
   * @param nodeId 需要查找的节点 ID
   * @param excludeBlock 可选：排除某个方块（用于“自己更新自己”的场景）
   */
  public Optional<SignNodeInfo> findByNodeId(NodeId nodeId, Block excludeBlock) {
    Objects.requireNonNull(nodeId, "nodeId");
    BlockKey excludeKey = excludeBlock != null ? key(excludeBlock) : null;
    return definitions.entrySet().stream()
        .filter(entry -> excludeKey == null || !excludeKey.equals(entry.getKey()))
        .map(Map.Entry::getValue)
        .filter(definition -> definition.definition().nodeId().equals(nodeId))
        .findFirst();
  }

  /**
   * 清掉节点留在别处的旧位置：TCC 节点搬到别的轨道方块时没有事件能清它，只有重建调度图才知道它现在在哪。
   *
   * @param worldId 世界
   * @param locations 节点的实地位置；没列出的节点不动
   */
  public void retainLocations(UUID worldId, Map<NodeId, RailBlockPos> locations) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(locations, "locations");
    boolean removed =
        definitions
            .values()
            .removeIf(
                info -> {
                  RailBlockPos actual = locations.get(info.definition().nodeId());
                  return actual != null
                      && worldId.equals(info.worldId())
                      && (actual.x() != info.x()
                          || actual.y() != info.y()
                          || actual.z() != info.z());
                });
    if (removed) {
      changed();
    }
  }

  /** 局部维护发布后，精确注销本世界已移除的编号；同格已经换好的其他牌子不受影响。 */
  public void removeNodes(UUID worldId, java.util.Set<NodeId> removed) {
    if (definitions
        .values()
        .removeIf(
            info ->
                worldId.equals(info.worldId()) && removed.contains(info.definition().nodeId()))) {
      changed();
    }
  }

  public Optional<SignNodeDefinition> remove(Block block) {
    Objects.requireNonNull(block, "block");
    SignNodeInfo removed = definitions.remove(key(block));
    if (removed != null) {
      debugLogger.accept(
          "移除节点注册 " + removed.definition().nodeId().value() + " @ " + formatLocation(block));
      changed();
    }
    return Optional.ofNullable(removed).map(SignNodeInfo::definition);
  }

  /**
   * 返回注册表快照。
   *
   * <p>出于线程安全与封装考虑，这里返回不可变 copy，而不是直接暴露内部 map。
   */
  public Map<String, SignNodeDefinition> snapshot() {
    // 返回快照以保护内部可变状态
    Map<String, SignNodeDefinition> snapshot = new java.util.HashMap<>();
    for (Map.Entry<BlockKey, SignNodeInfo> entry : definitions.entrySet()) {
      snapshot.put(entry.getKey().external(), entry.getValue().definition());
    }
    return Map.copyOf(snapshot);
  }

  /**
   * 返回包含坐标信息的注册表快照。
   *
   * <p>用于图构建与诊断输出；调用方不得依赖返回值的可变性。
   */
  public Map<String, SignNodeInfo> snapshotInfos() {
    Map<String, SignNodeInfo> snapshot = new java.util.HashMap<>();
    definitions.forEach((key, value) -> snapshot.put(key.external(), value));
    return Map.copyOf(snapshot);
  }

  public void clear() {
    definitions.clear();
    changed();
  }

  /** 删除指定世界的所有注册项（不会触发区块加载）。 */
  public void removeWorld(UUID worldId) {
    Objects.requireNonNull(worldId, "worldId");
    definitions
        .entrySet()
        .removeIf(entry -> entry != null && worldId.equals(entry.getValue().worldId()));
    changed();
  }

  /**
   * 将方块位置编码为稳定键。
   *
   * <p>必须使用 block 坐标的离散值，避免浮点位置引入误差；同时使用世界 UUID 而不是 world name，避免改名造成冲突。
   */
  private BlockKey key(Block block) {
    Location location = block.getLocation();
    World world = location.getWorld();
    if (world == null) {
      throw new IllegalArgumentException("牌子所在方块缺少世界信息");
    }
    return new BlockKey(
        world.getUID(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
  }

  /** 热路径直接比较 UUID 和坐标，只有导出注册表快照才需要旧格式文本键。 */
  private record BlockKey(UUID worldId, int x, int y, int z) {
    String external() {
      return worldId + ":" + x + ":" + y + ":" + z;
    }
  }

  /** 生成用于日志/提示的可读位置字符串（world + x,y,z）。 */
  private String formatLocation(Block block) {
    Location location = block.getLocation();
    World world = location.getWorld();
    return (world != null ? world.getName() : "unknown")
        + " ("
        + location.getBlockX()
        + ","
        + location.getBlockY()
        + ","
        + location.getBlockZ()
        + ")";
  }

  public record SignNodeInfo(
      SignNodeDefinition definition, UUID worldId, String worldName, int x, int y, int z) {
    public SignNodeInfo {
      Objects.requireNonNull(definition, "definition");
      Objects.requireNonNull(worldId, "worldId");
      Objects.requireNonNull(worldName, "worldName");
    }

    /** 以与旧提示一致的格式输出位置（world + x,y,z），供 UI/日志使用。 */
    public String locationText() {
      return worldName + " (" + x + "," + y + "," + z + ")";
    }
  }
}
