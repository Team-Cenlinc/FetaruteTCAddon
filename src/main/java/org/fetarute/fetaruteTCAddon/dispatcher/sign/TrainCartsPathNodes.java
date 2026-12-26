package org.fetarute.fetaruteTCAddon.dispatcher.sign;

import com.bergerkiller.bukkit.common.BlockLocation;
import com.bergerkiller.bukkit.tc.TrainCarts;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import com.bergerkiller.bukkit.tc.pathfinding.PathNode;
import com.bergerkiller.bukkit.tc.pathfinding.PathProvider;
import com.bergerkiller.bukkit.tc.pathfinding.PathWorld;
import com.bergerkiller.bukkit.tc.rails.RailLookup;
import com.bergerkiller.bukkit.tc.rails.RailLookup.TrackedSign;
import com.bergerkiller.bukkit.tc.rails.type.RailType;
import com.bergerkiller.bukkit.tc.signactions.SignAction;
import com.bergerkiller.bukkit.tc.signactions.SignActionType;
import java.util.Collection;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Function;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;

/**
 * 把节点牌子告诉 TrainCarts 的寻路表。
 *
 * <p>TC 的寻路表只在寻路走到牌子时才记下名字：放牌时它只拿名字查重名，{@code /train reroute} 也只从已登记的节点出发。一条线上没有已登记的节点时，TC
 * 永远走不到它，发车方向和按目的地选路都用不了，所以要主动通知 TC 从这根轨道开始找。
 *
 * <p>通知的时机：放 TCC 节点牌子时、启动时（已放好的 TCC 节点牌子）、建图后（已加载的节点）、发车时 TC 还给不出方向（兜底）。实体牌子不在放牌时通知：TC
 * 会沿连通的路网逐级重寻，每放一块就来一遍太贵，建图后统一处理。
 *
 * <p>这里只是排进 TC 自己的寻路队列（每 tick 限时处理），已登记的轨道 TC 会跳过。
 */
public final class TrainCartsPathNodes {

  /** 记住问过哪些轨道的上限，只为防止无限增长。 */
  private static final int MAX_ASKED_RAILS = 4096;

  /** 图里记的可能是牌子位置：牌子离所在轨道的水平距离（格）。 */
  private static final int SIGN_NEAR_RAIL_HORIZONTAL_BLOCKS = 1;

  /** 图里记的可能是牌子位置：牌子离所在轨道的高差（格）。 */
  private static final int SIGN_NEAR_RAIL_VERTICAL_BLOCKS = 3;

  private static final Set<BlockLocation> ASKED_RAILS = new HashSet<>();

  private TrainCartsPathNodes() {}

  /** 批量改牌成功后，从原轨道清掉旧名并让 TC 重新发现新名。 */
  public static void afterRename(Block rail, Optional<String> oldName) {
    announce(
        TrainCarts.plugin.getPathProvider(),
        rail.getWorld(),
        rail,
        oldName,
        TrainCartsPathNodes::declaredOnRail);
  }

  /**
   * 建牌通过后调用，TC 接下来要查重名。
   *
   * <p>节点冲突已经查过，TC 里还登记着这个名字的，通常是这块牌子改内容前的记录或已摘下的旧牌子（TCC 摘牌不触发 TC 的
   * destroy），先撤掉，否则玩家会收到“已存在同名目的地”的误报。 别处的轨道上还真挂着同名牌子（FTA 不管的 TC 原生牌子）就留着，让 TC 照常提示。
   * 这根轨道上已有的节点也要重新登记，TC 不会给已登记的轨道补新名字。
   *
   * @param event 建牌事件
   * @param destination 牌子提供的 TC 目的地名
   */
  public static void announce(SignActionEvent event, Optional<String> destination) {
    if (!event.hasRails()) {
      return;
    }
    announce(
        event.getTrainCarts().getPathProvider(),
        event.getWorld(),
        event.getRails(),
        destination,
        TrainCartsPathNodes::declaredOnRail);
  }

  /**
   * @param declaredOnRail 节点所在的轨道上还挂着声明这个名字的牌子
   */
  static void announce(
      PathProvider provider,
      World world,
      Block rail,
      Optional<String> destination,
      BiPredicate<PathNode, String> declaredOnRail) {
    PathWorld pathWorld = provider.getWorld(world);
    BlockLocation location = new BlockLocation(rail);
    destination.ifPresent(
        name -> {
          PathNode known = pathWorld.getNodeByName(name);
          if (known != null
              && (location.equals(known.location) || !declaredOnRail.test(known, name))) {
            known.rerouteConnected();
          }
        });
    PathNode onRail = pathWorld.getNodeAtRail(rail);
    if (onRail != null) {
      onRail.rerouteConnected();
    }
    provider.discoverFromRail(location);
  }

  /**
   * 已经放好的牌子不会再走建牌，由调用方列出轨道方块。
   *
   * @param provider TC 的寻路
   * @param world 世界
   * @param rails 挂着牌子的轨道方块
   */
  public static void discover(PathProvider provider, World world, Collection<RailBlockPos> rails) {
    for (RailBlockPos rail : rails) {
      provider.discoverFromRail(location(world, rail));
    }
  }

  /**
   * 发车时 TC 还给不出方向：请它看一眼这根轨道。每根轨道只问一次，问过还不认识就不再等它。
   *
   * @param provider TC 的寻路
   * @param rail 轨道方块
   */
  public static void discoverOnce(PathProvider provider, Block rail) {
    if (ASKED_RAILS.size() >= MAX_ASKED_RAILS) {
      ASKED_RAILS.clear();
    }
    BlockLocation location = new BlockLocation(rail);
    if (ASKED_RAILS.add(location)) {
      provider.discoverFromRail(location);
    }
  }

  /**
   * 建图后调用：把图里的节点和 TC 的寻路表对齐。
   *
   * @param world 世界
   * @param nodes 图里的节点
   * @param virtualRails 挂着牌子的 TCC 节点所在的轨道方块
   */
  public static void afterGraphBuild(
      World world, Collection<? extends RailNode> nodes, Collection<RailBlockPos> virtualRails) {
    afterGraphBuild(
        TrainCarts.plugin.getPathProvider(),
        world,
        nodes,
        virtualRails,
        node ->
            railOf(
                    world.getBlockAt(
                        node.worldPosition().getBlockX(),
                        node.worldPosition().getBlockY(),
                        node.worldPosition().getBlockZ()))
                .map(BlockLocation::new));
  }

  /**
   * TCC 的接口名是连接的序号，改过轨道后 TC 存的路由可能指向别的接口，所以 TCC 节点建图后一律重新寻路。 其余节点只处理 TC 不认识的、以及 TC
   * 记的位置已不对的，不去动连通的大路网。
   *
   * @param railOf 节点所在的轨道方块；图里记的可能是牌子位置
   */
  static void afterGraphBuild(
      PathProvider provider,
      World world,
      Collection<? extends RailNode> nodes,
      Collection<RailBlockPos> virtualRails,
      Function<RailNode, Optional<BlockLocation>> railOf) {
    PathWorld pathWorld = provider.getWorld(world);
    for (RailBlockPos rail : virtualRails) {
      BlockLocation location = location(world, rail);
      PathNode known = pathWorld.getNodeAtRail(location);
      if (known != null) {
        known.rerouteConnected();
      } else {
        provider.discoverFromRail(location);
      }
    }
    for (RailNode node : nodes) {
      Optional<String> name = declaredDestination(node);
      if (name.isEmpty()) {
        continue;
      }
      Vector position = node.worldPosition();
      PathNode known = pathWorld.getNodeByName(name.get());
      if (known != null && sameRail(known.location, position, virtualRails)) {
        continue;
      }
      if (known != null) {
        known.rerouteConnected();
      }
      // 局部建图仍会合并远端旧快照。读轨道会同步加载甚至生成区块，只在已加载处补登记。
      if (world.isChunkLoaded(position.getBlockX() >> 4, position.getBlockZ() >> 4)) {
        railOf.apply(node).ifPresent(provider::discoverFromRail);
      }
    }
  }

  /**
   * @return 这个节点在 TC 里声明的目的地名；道岔、传送门、自动闭塞点不是目的地
   */
  private static Optional<String> declaredDestination(RailNode node) {
    NodeType type = node.type();
    return type == NodeType.SWITCHER || type == NodeType.PORTAL || type == NodeType.AUTO_BLOCK
        ? Optional.empty()
        : node.trainCartsDestination();
  }

  /** TC 记的轨道和图里的位置是不是同一根：TCC 节点图里记的就是轨道，要完全一致；其余可能是牌子位置，靠近即算。 */
  private static boolean sameRail(
      BlockLocation known, Vector position, Collection<RailBlockPos> virtualRails) {
    int x = position.getBlockX();
    int y = position.getBlockY();
    int z = position.getBlockZ();
    if (virtualRails.contains(new RailBlockPos(x, y, z))) {
      return known.x == x && known.y == y && known.z == z;
    }
    return Math.abs(known.x - x) <= SIGN_NEAR_RAIL_HORIZONTAL_BLOCKS
        && Math.abs(known.z - z) <= SIGN_NEAR_RAIL_HORIZONTAL_BLOCKS
        && Math.abs(known.y - y) <= SIGN_NEAR_RAIL_VERTICAL_BLOCKS;
  }

  /**
   * 找节点所在的轨道方块。
   *
   * @param block 图或注册表里记的位置：TCC 节点就是轨道，实体牌子可能是牌子方块
   * @return 找不到轨道时为空
   */
  public static Optional<Block> railOf(Block block) {
    try {
      if (RailType.getType(block) != RailType.NONE) {
        return Optional.of(block);
      }
      RailPiece piece = RailLookup.discoverRailPieceFromSign(block);
      return piece == null || piece.isNone()
          ? Optional.empty()
          : Optional.ofNullable(piece.block());
    } catch (RuntimeException | LinkageError ex) {
      return Optional.empty();
    }
  }

  /** 查不清时按“还挂着”算：这时不撤，让 TC 照常提示，宁可多报不漏报。 */
  private static boolean declaredOnRail(PathNode node, String name) {
    try {
      Block rail = node.location.getBlock();
      if (rail == null) {
        return true;
      }
      RailPiece piece = RailPiece.create(rail);
      if (piece == null || piece.isNone()) {
        return false;
      }
      TrackedSign[] signs = RailLookup.discoverSignsAtRailPiece(piece);
      if (signs == null) {
        return true;
      }
      for (TrackedSign sign : signs) {
        SignAction action = sign == null ? null : sign.getAction();
        if (action != null
            && name.equals(
                action.getRailDestinationName(sign.createEvent(SignActionType.GROUP_ENTER)))) {
          return true;
        }
      }
      return false;
    } catch (RuntimeException | LinkageError ex) {
      return true;
    }
  }

  private static BlockLocation location(World world, RailBlockPos rail) {
    return new BlockLocation(world.getName(), rail.x(), rail.y(), rail.z());
  }
}
