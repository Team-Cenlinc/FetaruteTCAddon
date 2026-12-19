package org.fetarute.fetaruteTCAddon.drive.hud;

import com.bergerkiller.bukkit.common.wrappers.BlockData;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

/** 只画给列检员本人看的检查点：每个点一个发光小方块，配一个看不见的点击范围。全部走数据包，服务器上没有实体，别的玩家看不到也点不到。只在主线程使用。 */
public final class InspectionMarks {

  /** 检查点的样子。 */
  public enum Look {
    /** 未敲：琥珀色。 */
    PENDING(Material.ORANGE_CONCRETE, 0xFFAA00),
    /** 已敲：白色。 */
    KNOCKED(Material.WHITE_CONCRETE, 0xFFFFFF),
    /** 正在修：黄色。 */
    REPAIRING(Material.YELLOW_CONCRETE, 0xFFFF55),
    /** 已处理，复盘时判对：绿色。 */
    TREATED(Material.LIME_CONCRETE, 0x55FF55),
    /** 复盘·漏判：红色。 */
    MISSED(Material.RED_CONCRETE, 0xFF5555),
    /** 复盘·误判：黄色。 */
    FALSE_CALL(Material.YELLOW_CONCRETE, 0xFFFF55),
    /** 复盘·没敲：灰色。 */
    SKIPPED(Material.GRAY_CONCRETE, 0x8A8A8A);

    private final Material material;
    private final int glow;

    Look(Material material, int glow) {
      this.material = material;
      this.glow = glow;
    }
  }

  /**
   * 一个要画的点。
   *
   * @param index 单上的序号，点到时据此认点
   * @param center 点的中心
   * @param look 样子
   */
  public record Mark(int index, Vector center, Look look) {}

  /** 小方块的边长（格）。 */
  private static final float BLOCK_SIZE = 0.35f;

  /** 渲染距离倍率：1 为 64 格。 */
  private static final float VIEW_RANGE = 1.0f;

  private static final int MOVE_TICKS = 2;

  private static final class Slot {
    final ClientBlockDisplay block =
        new ClientBlockDisplay(
            new Vector(BLOCK_SIZE, BLOCK_SIZE, BLOCK_SIZE), VIEW_RANGE, MOVE_TICKS);
    final ClientInteraction hitbox;
    Look look;
    int index = -1;

    Slot(float width, float height) {
      this.hitbox = new ClientInteraction(width, height);
      block.setForward(new Vector(0.0, 0.0, 1.0));
    }
  }

  private final float hitboxWidth;
  private final float hitboxHeight;
  private final List<Slot> slots = new ArrayList<>();

  /**
   * @param hitboxWidth 点击范围的宽（格）
   * @param hitboxHeight 点击范围的高（格）
   */
  public InspectionMarks(float hitboxWidth, float hitboxHeight) {
    this.hitboxWidth = hitboxWidth;
    this.hitboxHeight = hitboxHeight;
  }

  /** 这一拍把这些点画上，多余的撤掉。 */
  public void show(Player player, World world, List<Mark> marks) {
    for (int i = 0; i < marks.size(); i++) {
      if (i == slots.size()) {
        slots.add(new Slot(hitboxWidth, hitboxHeight));
      }
      Mark mark = marks.get(i);
      Slot slot = slots.get(i);
      slot.index = mark.index();
      if (slot.look != mark.look()) {
        slot.look = mark.look();
        slot.block.setAppearance(BlockData.fromMaterial(mark.look().material), mark.look().glow);
      }
      Vector center = mark.center();
      slot.block.sync(
          player,
          world,
          new Vector(center.getX(), center.getY() - BLOCK_SIZE / 2.0, center.getZ()));
      slot.hitbox.sync(
          player,
          world,
          new Vector(center.getX(), center.getY() - hitboxHeight / 2.0, center.getZ()));
    }
    for (int i = marks.size(); i < slots.size(); i++) {
      clear(slots.get(i), player);
    }
  }

  /** 全部撤掉。玩家已离线时为 {@code null}。 */
  public void hide(Player player) {
    slots.forEach(slot -> clear(slot, player));
  }

  private static void clear(Slot slot, Player player) {
    slot.block.destroy(player);
    slot.hitbox.destroy(player);
    slot.index = -1;
  }

  /** 这个实体编号是哪个点的点击范围；不是时为空。 */
  public OptionalInt pointAt(int entityId) {
    for (Slot slot : slots) {
      if (slot.index >= 0 && slot.hitbox.entityId() == entityId) {
        return OptionalInt.of(slot.index);
      }
    }
    return OptionalInt.empty();
  }
}
