package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import com.bergerkiller.bukkit.tc.actions.MemberActionLaunchDirection;
import com.bergerkiller.bukkit.tc.controller.components.ActionTracker;
import com.bergerkiller.bukkit.tc.offline.train.format.OfflineDataBlock;
import java.io.IOException;
import java.util.function.Function;

/**
 * 列车卸载时由 TrainCarts 保存方向和发车状态，再附加原格式的曲线状态。
 *
 * <p>关服时 Paper 可能先关闭本插件的类加载器，TrainCarts 仍按动作类型调用已登记的序列化器。 在登记时绑定子块写入方法和状态访问器，避免首次保存延迟到停用后才解析 TC
 * 类型或创建回调。
 */
abstract class CurveActionSerializer<T extends MemberActionLaunchDirection>
    extends MemberActionLaunchDirection.BaseSerializer<T> {
  @FunctionalInterface
  private interface ChildWriter {
    void add(OfflineDataBlock data, String key, OfflineDataBlock.DataWriter state)
        throws IOException;
  }

  private static final ChildWriter WRITE = OfflineDataBlock::addChild;
  private final String key;
  private final Function<T, OfflineDataBlock.DataWriter> state;

  CurveActionSerializer(String key, Function<T, OfflineDataBlock.DataWriter> state) {
    this.key = key;
    this.state = state;
  }

  @Override
  public final boolean save(T action, OfflineDataBlock data, ActionTracker tracker)
      throws IOException {
    if (!super.save(action, data, tracker)) {
      return false;
    }
    WRITE.add(data, key, state.apply(action));
    return true;
  }
}
