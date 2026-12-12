package org.fetarute.fetaruteTCAddon.dispatcher.graph.interaction;

import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.rails.RailLookup;
import com.bergerkiller.bukkit.tc.rails.RailLookup.TrackedSign;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsRailBlockAccess;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.GraphSignParsers;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SwitcherSignDefinitionParser;

/**
 * 将玩家点击的牌子或轨道方块解析为调度图节点。
 *
 * <p>调试棍、限速设置棍都需要一致的选点体验：直接点节点牌子时优先读 registry，点击轨道时按 TrainCarts
 * 轨道锚点反查附近节点牌子。这里集中这套规则，避免写入类工具与只读诊断工具出现不同的节点识别结果。
 *
 * <p>TCC 道岔节点不进注册表，按轨道方块上的虚拟道岔牌子解析，见 {@link #virtualSwitcherAt(Block)}。
 */
public final class GraphNodeClickResolver {

  private static final int RAIL_SIGN_SCAN_RADIUS = 2;
  private static final double SIGHT_REACH_BLOCKS = 6.0;
  private static final double SIGHT_STEP_BLOCKS = 0.2;

  /** 视线经过的方块。 */
  interface SightProbe {
    /** 这个方块上注册的节点。 */
    Optional<SignNodeDefinition> nodeAt(int x, int y, int z);

    /** 这个方块挡视线。 */
    boolean blocksSight(int x, int y, int z);
  }

  private final FetaruteTCAddon plugin;
  private final SignNodeRegistry registry;

  public GraphNodeClickResolver(FetaruteTCAddon plugin, SignNodeRegistry registry) {
    this.plugin = java.util.Objects.requireNonNull(plugin, "plugin");
    this.registry = java.util.Objects.requireNonNull(registry, "registry");
  }

  /**
   * 沿玩家视线找注册的节点。
   *
   * <p>TCC 轨道悬在空中，没有实体方块，点击事件拿不到它：只能沿视线逐格查注册表，TCC 节点注册的正是轨道方块；不进注册表的 TCC
   * 道岔节点按这格轨道上的虚拟道岔牌子认。视线碰到实体方块就停，不隔墙选点；也不越过点中的方块，轨道、牌子这类方块不算实体，不能穿过去选到后面的节点。
   *
   * @param player 玩家
   * @param clicked 点中的方块；点空气时为 {@code null}
   * @param registry 节点注册表
   * @return 视线上最近的节点；玩家手够不到或中间被挡时为空
   */
  public static Optional<SignNodeDefinition> alongSight(
      Player player, Block clicked, SignNodeRegistry registry) {
    Location eye = player == null ? null : player.getEyeLocation();
    if (eye == null || eye.getWorld() == null || registry == null) {
      return Optional.empty();
    }
    return march(
        eye.toVector(),
        eye.getDirection(),
        SIGHT_REACH_BLOCKS,
        stoppingAt(clicked, probeOf(eye.getWorld(), registry)));
  }

  /**
   * 视线逐格查的内容：先查注册表，再查这格轨道上的 TCC 虚拟道岔牌子。
   *
   * <p>道岔节点不进注册表（注册表只登记节点牌子，供查重名），实体道岔牌子点牌子本身就能解析；TCC 的道岔牌子没有方块可点，只能按轨道方块问 TrainCarts。
   */
  static SightProbe probeOf(World world, SignNodeRegistry registry) {
    return new SightProbe() {
      @Override
      public Optional<SignNodeDefinition> nodeAt(int x, int y, int z) {
        Block block = world.getBlockAt(x, y, z);
        return registry.get(block).or(() -> virtualSwitcherAt(block));
      }

      @Override
      public boolean blocksSight(int x, int y, int z) {
        return world.getBlockAt(x, y, z).isSolid();
      }
    };
  }

  /**
   * 轨道方块上 TCC 虚拟道岔牌子对应的道岔节点，节点 ID 与建图同一口径（取牌子所挂的轨道方块）。
   *
   * <p>只认虚拟牌子：实体道岔牌子照旧按点中的牌子或轨道附近的牌子解析，选点结果不变。轨道一圈的区块没全加载时不查，免得 TrainCarts 查牌子柱时同步加载区块。
   *
   * @param railBlock 轨道方块
   * @return 不是轨道、没有寻路道岔虚拟牌子或查询出错时为空
   */
  public static Optional<SignNodeDefinition> virtualSwitcherAt(Block railBlock) {
    if (railBlock == null) {
      return Optional.empty();
    }
    try {
      RailBlockPos pos = new RailBlockPos(railBlock.getX(), railBlock.getY(), railBlock.getZ());
      if (!TrainCartsRailBlockAccess.chunksAroundLoaded(railBlock.getWorld(), pos)) {
        return Optional.empty();
      }
      RailPiece piece = RailPiece.create(railBlock);
      if (piece == null || piece.isNone()) {
        return Optional.empty();
      }
      return virtualSwitcherOf(RailLookup.discoverSignsAtRailPiece(piece));
    } catch (RuntimeException | LinkageError ex) {
      return Optional.empty();
    }
  }

  /** 一段轨道上的牌子里，第一块寻路道岔虚拟牌子对应的道岔节点；实体牌子跳过。 */
  static Optional<SignNodeDefinition> virtualSwitcherOf(TrackedSign[] signs) {
    if (signs == null) {
      return Optional.empty();
    }
    for (TrackedSign sign : signs) {
      if (sign == null || sign.isRealSign()) {
        continue;
      }
      Optional<SignNodeDefinition> switcher = SwitcherSignDefinitionParser.parse(sign);
      if (switcher.isPresent()) {
        return switcher;
      }
    }
    return Optional.empty();
  }

  /** 视线到点中的方块为止。 */
  static SightProbe stoppingAt(Block clicked, SightProbe probe) {
    return clicked == null
        ? probe
        : new SightProbe() {
          @Override
          public Optional<SignNodeDefinition> nodeAt(int x, int y, int z) {
            return probe.nodeAt(x, y, z);
          }

          @Override
          public boolean blocksSight(int x, int y, int z) {
            return (x == clicked.getX() && y == clicked.getY() && z == clicked.getZ())
                || probe.blocksSight(x, y, z);
          }
        };
  }

  /** 从 {@code origin} 沿 {@code direction} 逐格走，先查节点再看挡不挡，所以挡视线的方块上注册的节点本身能被选中。 */
  static Optional<SignNodeDefinition> march(
      Vector origin, Vector direction, double reach, SightProbe probe) {
    if (direction.lengthSquared() <= 0.0) {
      return Optional.empty();
    }
    Vector unit = direction.clone().normalize();
    int lastX = Integer.MIN_VALUE;
    int lastY = Integer.MIN_VALUE;
    int lastZ = Integer.MIN_VALUE;
    for (double travelled = 0.0; travelled <= reach; travelled += SIGHT_STEP_BLOCKS) {
      int x = (int) Math.floor(origin.getX() + unit.getX() * travelled);
      int y = (int) Math.floor(origin.getY() + unit.getY() * travelled);
      int z = (int) Math.floor(origin.getZ() + unit.getZ() * travelled);
      if (x == lastX && y == lastY && z == lastZ) {
        continue;
      }
      lastX = x;
      lastY = y;
      lastZ = z;
      Optional<SignNodeDefinition> node = probe.nodeAt(x, y, z);
      if (node.isPresent()) {
        return node;
      }
      if (probe.blocksSight(x, y, z)) {
        return Optional.empty();
      }
    }
    return Optional.empty();
  }

  /** 沿玩家视线找这个解析器注册表里的节点，见 {@link #alongSight(Player, Block, SignNodeRegistry)}。 */
  public Optional<SignNodeDefinition> alongSight(Player player, Block clicked) {
    return alongSight(player, clicked, registry);
  }

  /** 解析“牌子或轨道”对应的节点定义。 */
  public Optional<SignNodeDefinition> resolveNodeFromBlock(Block clicked) {
    if (clicked == null) {
      return Optional.empty();
    }

    Optional<SignNodeDefinition> signOpt = resolveNodeFromSignBlock(clicked);
    if (signOpt.isPresent()) {
      return signOpt;
    }
    return resolveNodeFromRailBlock(clicked);
  }

  /** 优先通过 registry/牌子解析节点定义。 */
  private Optional<SignNodeDefinition> resolveNodeFromSignBlock(Block block) {
    if (block == null) {
      return Optional.empty();
    }
    return registry.get(block).or(() -> parseSignBlock(block));
  }

  /** 解析可见牌子（含 TrainCarts switcher 牌子）。 */
  private Optional<SignNodeDefinition> parseSignBlock(Block block) {
    if (block == null) {
      return Optional.empty();
    }
    BlockState state = block.getState();
    if (!(state instanceof Sign sign)) {
      return Optional.empty();
    }
    return GraphSignParsers.parse(sign);
  }

  /**
   * 从轨道方块反推其对应的节点牌子。
   *
   * <p>用于支持“点击轨道也能获取节点信息”的交互。
   */
  private Optional<SignNodeDefinition> resolveNodeFromRailBlock(Block railBlock) {
    if (railBlock == null) {
      return Optional.empty();
    }
    RailPiece piece = RailPiece.create(railBlock);
    if (piece == null || piece.isNone()) {
      return Optional.empty();
    }

    TrainCartsRailBlockAccess access = new TrainCartsRailBlockAccess(railBlock.getWorld());
    Block canonical = piece.block();
    RailBlockPos railPos = new RailBlockPos(canonical.getX(), canonical.getY(), canonical.getZ());
    if (!access.isRail(railPos)) {
      return Optional.empty();
    }

    List<Block> candidates = new ArrayList<>();
    for (int dx = -RAIL_SIGN_SCAN_RADIUS; dx <= RAIL_SIGN_SCAN_RADIUS; dx++) {
      for (int dy = -RAIL_SIGN_SCAN_RADIUS; dy <= RAIL_SIGN_SCAN_RADIUS; dy++) {
        for (int dz = -RAIL_SIGN_SCAN_RADIUS; dz <= RAIL_SIGN_SCAN_RADIUS; dz++) {
          candidates.add(railBlock.getRelative(dx, dy, dz));
        }
      }
    }

    SignNodeDefinition best = null;
    int bestDistance = Integer.MAX_VALUE;
    int anchorRadius = plugin.getConfigManager().current().graphSettings().signAnchorSearchRadius();
    for (Block candidate : candidates) {
      Optional<SignNodeDefinition> defOpt = resolveNodeFromSignBlock(candidate);
      if (defOpt.isEmpty()) {
        continue;
      }
      Set<RailBlockPos> anchors =
          access.findNearestRailBlocks(
              new RailBlockPos(candidate.getX(), candidate.getY(), candidate.getZ()), anchorRadius);
      if (!anchors.contains(railPos)) {
        continue;
      }
      int distance =
          Math.abs(candidate.getX() - railBlock.getX())
              + Math.abs(candidate.getY() - railBlock.getY())
              + Math.abs(candidate.getZ() - railBlock.getZ());
      if (best == null || distance < bestDistance) {
        best = defOpt.get();
        bestDistance = distance;
      }
    }
    // 附近没有实体牌子能对上这段轨道时，再看轨道上有没有 TCC 虚拟道岔牌子
    return Optional.ofNullable(best).or(() -> virtualSwitcherAt(canonical));
  }
}
