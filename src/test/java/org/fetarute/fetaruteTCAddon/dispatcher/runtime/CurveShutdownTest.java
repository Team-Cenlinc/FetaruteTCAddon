package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.bergerkiller.bukkit.tc.actions.Action;
import com.bergerkiller.bukkit.tc.actions.registry.ActionRegistry;
import com.bergerkiller.bukkit.tc.offline.train.format.OfflineDataBlock;
import java.net.URL;
import java.net.URLClassLoader;
import org.bukkit.block.BlockFace;
import org.fetarute.fetaruteTCAddon.dispatcher.eta.model.SpeedCurve;
import org.junit.jupiter.api.Test;

/** 模拟 Paper 先关闭 FTA 再由 TrainCarts 首次保存动作。关闭后禁止解析尚未加载的插件依赖。 */
class CurveShutdownTest {
  private static final class PluginLoader extends URLClassLoader {
    boolean stopped;

    PluginLoader() {
      super(
          new URL[] {StopCurveAction.class.getProtectionDomain().getCodeSource().getLocation()},
          CurveShutdownTest.class.getClassLoader());
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
      synchronized (getClassLoadingLock(name)) {
        Class<?> type = findLoadedClass(name);
        if (type == null) {
          if (stopped
              && (name.startsWith("com.bergerkiller.") || name.startsWith("org.fetarute."))) {
            throw new ClassNotFoundException("停用后首次解析 " + name);
          }
          type =
              name.startsWith(CurveActionSerializer.class.getName())
                      || name.startsWith(StopCurveAction.class.getName())
                      || name.startsWith(CurveLaunchAction.class.getName())
                  ? findClass(name)
                  : super.loadClass(name, false);
        }
        if (resolve) {
          resolveClass(type);
        }
        return type;
      }
    }
  }

  @Test
  void firstStopSaveAfterDisable() throws Exception {
    verifySave(StopCurveAction.class, "fta-stop-curve", 9 * Double.BYTES + 1);
  }

  @Test
  void firstLaunchSaveAfterDisable() throws Exception {
    verifySave(CurveLaunchAction.class, "fta-curve-launch", 4 * Double.BYTES);
  }

  @SuppressWarnings("unchecked")
  private static void verifySave(Class<?> type, String child, int length) throws Exception {
    // TC 父类写入依赖服务器原生类型。只执行本插件子块的真实写入。
    var data = mock(OfflineDataBlock.class);
    var saved = OfflineDataBlock.create("action");
    when(data.addChild(eq(child), any(OfflineDataBlock.DataWriter.class)))
        .thenAnswer(
            call -> saved.addChild(child, call.getArgument(1, OfflineDataBlock.DataWriter.class)));
    Action action;
    ActionRegistry.Serializer<Action> serializer;
    try (var loader = new PluginLoader()) {
      var isolated = loader.loadClass(type.getName());
      var ctor = loader.loadClass(type.getName() + "$Serializer").getDeclaredConstructor();
      assertTrue(ctor.trySetAccessible());
      serializer = (ActionRegistry.Serializer<Action>) ctor.newInstance();
      if (type == StopCurveAction.class) {
        action =
            (Action)
                isolated
                    .getConstructor(SpeedCurve.class, double.class, double.class, BlockFace.class)
                    .newInstance(new SpeedCurve(1, 1), 1.2, 20., BlockFace.NORTH);
      } else {
        var launch = isolated.getDeclaredConstructor(double.class, double.class, BlockFace.class);
        assertTrue(launch.trySetAccessible());
        action = (Action) launch.newInstance(1.2, 1., BlockFace.NORTH);
      }
      loader.stopped = true;
    }
    assertTrue(serializer.save(action, data, null));
    assertEquals(length, saved.findChildOrThrow(child).data.length);
  }
}
