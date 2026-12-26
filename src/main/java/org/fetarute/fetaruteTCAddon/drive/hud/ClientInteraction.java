package org.fetarute.fetaruteTCAddon.drive.hud;

import com.bergerkiller.bukkit.common.utils.EntityUtil;
import com.bergerkiller.bukkit.common.utils.PacketUtil;
import com.bergerkiller.bukkit.common.wrappers.DataWatcher;
import com.bergerkiller.generated.net.minecraft.network.protocol.game.PacketPlayOutEntityDestroyHandle;
import com.bergerkiller.generated.net.minecraft.network.protocol.game.PacketPlayOutEntityMetadataHandle;
import com.bergerkiller.generated.net.minecraft.network.protocol.game.PacketPlayOutEntityTeleportHandle;
import com.bergerkiller.generated.net.minecraft.network.protocol.game.PacketPlayOutSpawnEntityHandle;
import com.bergerkiller.generated.net.minecraft.world.entity.InteractionHandle;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

/**
 * 只存在于一名玩家客户端的交互实体：看不见，只有一个能点到的范围。服务器上没有这个实体（不存档、不参与实体运算、其他玩家收不到）。
 *
 * <p>客户端点到它照常发实体交互包，带着这里的实体编号；服务器按编号认点（见 {@code DrivePacketListener}）。TrainCarts 的 {@code HITBOX}
 * 附件也是这样做的。实体编号取服务器的实体计数，不会与真实实体冲突。只在服务器主线程使用。
 */
final class ClientInteraction {

  /** 位置变化小于这个距离（格）不发移动包。 */
  private static final double MOVE_EPSILON_SQUARED = 0.05 * 0.05;

  private final int entityId = EntityUtil.getUniqueEntityId();
  private final UUID entityUuid = UUID.randomUUID();
  private final DataWatcher metadata = new DataWatcher();

  private UUID spawnedWorld;
  private Vector sentPosition;

  /**
   * @param width 宽（格）
   * @param height 高（格）
   */
  ClientInteraction(float width, float height) {
    metadata.set(InteractionHandle.DATA_WIDTH, width);
    metadata.set(InteractionHandle.DATA_HEIGHT, height);
    // 客户端按“已响应”处理：挥手，不再另发一个用物品的包。
    metadata.set(InteractionHandle.DATA_RESPONSE, true);
  }

  int entityId() {
    return entityId;
  }

  /** 把位置同步给玩家；还没发过或换了世界时整个生成。{@code position} 是范围的底面中心。 */
  void sync(Player player, World world, Vector position) {
    if (spawnedWorld != null && !spawnedWorld.equals(world.getUID())) {
      destroy(player);
    }
    if (spawnedWorld == null) {
      PacketPlayOutSpawnEntityHandle spawn = PacketPlayOutSpawnEntityHandle.createNew();
      spawn.setEntityId(entityId);
      spawn.setEntityUUID(entityUuid);
      spawn.setEntityType(EntityType.INTERACTION);
      spawn.setPosX(position.getX());
      spawn.setPosY(position.getY());
      spawn.setPosZ(position.getZ());
      spawn.setMotX(0.0);
      spawn.setMotY(0.0);
      spawn.setMotZ(0.0);
      spawn.setYaw(0.0f);
      spawn.setPitch(0.0f);
      PacketUtil.sendPacket(player, spawn);
      PacketUtil.sendPacket(
          player, PacketPlayOutEntityMetadataHandle.createNew(entityId, metadata, true));
      metadata.packChanges();
      spawnedWorld = world.getUID();
      sentPosition = position.clone();
      return;
    }
    if (sentPosition.distanceSquared(position) > MOVE_EPSILON_SQUARED) {
      PacketUtil.sendPacket(
          player,
          PacketPlayOutEntityTeleportHandle.createNew(
              entityId, position.getX(), position.getY(), position.getZ(), 0.0f, 0.0f, false));
      sentPosition = position.clone();
    }
  }

  /** 让玩家的客户端移除它；没有发过时什么也不做。玩家已离线时传 {@code null}，只清记录。 */
  void destroy(Player player) {
    if (spawnedWorld != null && player != null && player.isOnline()) {
      PacketUtil.sendPacket(player, PacketPlayOutEntityDestroyHandle.createNewSingle(entityId));
    }
    spawnedWorld = null;
    sentPosition = null;
  }
}
