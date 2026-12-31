package org.fetarute.fetaruteTCAddon.dispatcher.graph.sync;

import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;

/** 普通轨的玩家编辑入口。先按占用拒绝施工，最终未取消才写待重建。日常供电变化不走全图编辑流程。 */
public final class RailEditListener implements Listener {
  private final RailGraphService graphs;
  private final RailNodeIncrementalSync sync;
  private final BiPredicate<World, Set<RailFootprintCell>> allowed;
  private final Consumer<RailGraphService.TrackEdit> completed;
  private final LocaleManager locale;

  public RailEditListener(
      RailGraphService graphs,
      RailNodeIncrementalSync sync,
      BiPredicate<World, Set<RailFootprintCell>> allowed,
      Consumer<RailGraphService.TrackEdit> completed,
      LocaleManager locale) {
    this.graphs = Objects.requireNonNull(graphs, "graphs");
    this.sync = Objects.requireNonNull(sync, "sync");
    this.allowed = Objects.requireNonNull(allowed, "allowed");
    this.completed = Objects.requireNonNull(completed, "completed");
    this.locale = Objects.requireNonNull(locale, "locale");
  }

  /** 同列及四邻可能因坡道或新接入改变走向。只反查内存索引，不访问相邻区块。 */
  Set<RailFootprintCell> affected(Block block) {
    var world = block.getWorld().getUID();
    var result = new HashSet<RailFootprintCell>();
    for (int dx = -1; dx <= 1; dx++) {
      for (int dz = -1; dz <= 1; dz++) {
        if (Math.abs(dx) + Math.abs(dz) > 1) {
          continue;
        }
        for (int dy = -1; dy <= 1; dy++) {
          var cell = new RailFootprintCell(block.getX() + dx, block.getY() + dy, block.getZ() + dz);
          if (graphs.placementOf(world, cell) != RailGraphService.CellPlacement.OFF_GRAPH) {
            result.add(cell);
          }
        }
      }
    }
    if (!result.isEmpty()) {
      result.add(new RailFootprintCell(block.getX(), block.getY(), block.getZ()));
    }
    return result;
  }

  private boolean permit(Player player, Block block) {
    var cells = affected(block);
    if (!cells.isEmpty() && !allowed.test(block.getWorld(), cells)) {
      player.sendMessage(locale.component("graph.rail-edit-denied"));
      return false;
    }
    return true;
  }

  private void record(Player player, Block block) {
    var cells = affected(block);
    if (cells.isEmpty() && graphs.getStaleState(block.getWorld()).isEmpty()) {
      graphs.recordTrackSourceChange(block.getWorld().getUID());
      return;
    }
    if (sync.markTrackEdited(block.getWorld(), cells, completed)
        != RailNodeIncrementalSync.TrackEditOutcome.IGNORED) {
      player.sendMessage(locale.component("graph.rail-edit-rebuild"));
    }
  }

  /** 高频事件只读方块类型，不为每次普通挖掘构造 BlockData。 */
  private static boolean rail(Material type) {
    return switch (type) {
      case RAIL, POWERED_RAIL, DETECTOR_RAIL, ACTIVATOR_RAIL -> true;
      default -> false;
    };
  }

  private static boolean rail(BlockPlaceEvent event) {
    return rail(event.getBlock().getType()) || rail(event.getBlockReplacedState().getType());
  }

  /** 拆支撑时按其正上方的实际轨道坐标反查，同列不加载新区块。 */
  private static Optional<Block> affectedRail(Block block) {
    if (rail(block.getType())) {
      return Optional.of(block);
    }
    if (block.getY() + 1 >= block.getWorld().getMaxHeight()) {
      return Optional.empty();
    }
    return Optional.of(block.getRelative(BlockFace.UP)).filter(above -> rail(above.getType()));
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void breaking(BlockBreakEvent event) {
    if (affectedRail(event.getBlock())
        .filter(block -> !permit(event.getPlayer(), block))
        .isPresent()) {
      event.setCancelled(true);
    }
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void placing(BlockPlaceEvent event) {
    if (rail(event) && !permit(event.getPlayer(), event.getBlock())) {
      event.setCancelled(true);
    }
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void broken(BlockBreakEvent event) {
    if (!event.isCancelled()) {
      affectedRail(event.getBlock()).ifPresent(block -> record(event.getPlayer(), block));
    }
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void placed(BlockPlaceEvent event) {
    if (!event.isCancelled() && event.canBuild() && rail(event)) {
      record(event.getPlayer(), event.getBlock());
    }
  }
}
